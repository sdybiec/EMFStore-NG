# What access control protects — and what it cannot

*For developers building on Vellum, and for anyone assessing what a permission grant here actually means.*

[Authentication & access control](../authentication-and-access-control.md) is the operator's document: the
providers, the config recipes, the deployment postures, where the pepper lives. This is the other half — the
design questions behind that mechanism, and in particular the one an offline-first platform cannot avoid.

The short version of that one: **a permission is enforced at the server, and an offline client is not at the
server.**

---

## 1. Two layers that never mix

Authentication answers *are these credentials valid, and for whom*, and produces a **session**. Authorization
answers *may this user take this action on this project*, and consumes one.

> A valid session says nothing about permissions, and a permission grant is meaningless without a session behind
> it.

Both are small SPIs in the neutral core with in-memory defaults, and infrastructure implementations alongside.
That split is why adding LDAP, OIDC or a local password store is configuration rather than a code change — and
why extending *authorization* is a new implementation behind an existing seam rather than a redesign of the call
path.

## 2. The vocabulary is deliberately tiny

Each user holds at most **one role** per project, roles are **ranked and cumulative**, and each guarded call
names an **action** carrying the minimum role it requires.

| Action | Needs | Guards |
|---|---|---|
| `READ` | `READER` | checkout, history, diff, snapshot stream |
| `WRITE` | `WRITER` | commit, update, sync, lock |
| `ADMINISTER` | `ADMIN` | share, delete, manage permissions |

Access is granted exactly when the user's role satisfies the action's required role. There are no negative
grants, no per-verb exceptions, no precedence rules — because those are where permission systems become
unreadable, and an unreadable permission system is one nobody can audit.

The cost is real and worth stating: three levels cannot express "may edit the ledger but only read the
org chart" inside one project. §6 is about that.

## 3. The project is the unit — and what that means offline

This is the part a design document has to say plainly, because the mechanism does not say it and it changes what
a grant means.

A `READ` grant permits `checkout`, and **checkout returns the whole project graph**. Once it lands, the entire
project is on that person's disk, outside every ACL, for as long as they keep it. Revoking the grant later stops
the *next* checkout; it does not reach back.

> **Enforcement granularity is not transport granularity.** The server authorizes a call; the call hands over a
> project.

That is not a defect to be fixed by tightening the check — it is what offline-first *is*. Every offline platform
makes this trade, and stating it is the difference between a user who understands their threat model and one who
does not. Concretely:

- A `READ` grant is a grant of **the whole project's contents, permanently**, not a lease on them.
- Revocation is about future access and future writes, not about copies already made.
- If a subset of a project must not reach someone's laptop, it belongs in **a different project** — the unit of
  authorization is also the unit of distribution, and that is not a coincidence.

The same logic runs the other way for writes, and there the platform is stronger: a client can edit offline all
it likes, but nothing it did becomes real until a commit is authorized. Local edits are not a partial success.

## 4. Two grant mechanics that carry invariants

**Sharing makes the sharer an admin.** The first person to publish a project immediately owns it, because a
project that arrives with no administrator is a project nobody can administer — including to fix that.

**A project must always keep at least one admin.** The sole admin can be neither revoked nor demoted, and the
attempt raises a distinct type rather than a generic failure.

The transport side of that second one is worth reading even if you never touch permissions, because it records a
mapping rule the hard way:

> The type maps to `409 Conflict` **by name**, with a header naming the conflict, so the client rebuilds the type
> rather than guessing from the status. It once relied on a blanket rule mapping a general runtime exception to
> 409 — which worked for this class and was wrong for everything else that rule caught: the client turns 409 into
> a commit rejection, so datastore failures reached clients claiming a stale base.

**Name the type; do not map a category.** A status code is a channel with almost no capacity, and a rule that
fits one sender will be used by the next one.

## 5. Where enforcement sits, and the check that does not exist

Every guarded call goes through one secured facade wrapping the service, which resolves the session and checks
the action before delegating. One place, one pattern, easy to read.

Except there are **three** correct patterns in that class, and they look alike from outside:

| Pattern | Used for | Example |
|---|---|---|
| **Guard** | A project-scoped call | commit checks `WRITE` before doing anything |
| **Filter** | A listing | listing projects resolves the session and returns only the ones the caller can read |
| **Session only** | A node-scoped call | the metamodel catalog is shared across projects, so it needs a session and no role |

All three are right. What does not exist is anything that tells them apart from a **fourth** case: a
project-scoped method where the guard was simply forgotten.

That case is invisible in exactly the way this repository keeps finding. An unguarded method behaves identically
to a guarded one for every authorized caller, which is everyone who tests it. Nothing throws, nothing logs, and
the defect surfaces only when someone unauthorized calls it — which is to say, when it matters.

I read the facade's public surface while writing this and **found no such method**: the unguarded ones are the
builders, the session-scoped reads, the overloads that delegate to a guarded sibling, and share, which creates
the ACL entry rather than checking one. That is a sample, not a guarantee. The property "every project-scoped
call is guarded" is currently maintained by review, and a reflective completeness check — every method taking a
project id either guards, filters, or is listed as deliberately session-scoped — is the shape that would make it
maintained by the build instead.

## 6. Model-level permissions: proposed, not built

Wanting "Alice may edit `/payments/ledger` but only read `/hr/org-chart`" without splitting every such boundary
into its own project is reasonable, and the design exists as a **proposal**. Two things make it hard, and neither
is the ACL storage:

**The resource is versioned, branchy data.** The directory tree is model content: a node exists on one branch and
not another, moves between folders across versions, and looks different under a historical checkout. Any scheme
has to say *which version of the tree* a decision resolves against — and where the ACL itself lives relative to
the content it governs.

**The operation being authorized is project-atomic.** A commit applies a flat list of operations that may touch
elements anywhere in the project. A per-model decision has to be made *inside* a call that is currently
all-or-nothing.

What makes it tractable is that each operation already names its target, so it can be resolved up its container
chain to the owning model node. The proposal keeps `Role` and `Action` unchanged and grows only the *subject* of
a check from a project id to a project id plus a node — off by default, so a project with no model-level grants
behaves exactly as today.

That shape is worth copying whenever a permission model has to grow: **widen the subject, not the vocabulary.**
Adding a fourth role or a per-verb exception changes every decision in the system; adding a dimension to the
subject changes only the decisions that opt in.

## 7. A second tier, kept separate on purpose

The operator control surface — drain, reconcile, restore, tenant lifecycle, live config — is **not** governed by
per-project ACLs. It is gated by a flat server-operator role, and every call resolves the session, checks that
role, and writes an audit record.

Keeping it separate is the point. A project admin administers a project; an operator administers the node. Fusing
them would mean the most-granted role in the system also carried the keys to the machine. Keep that tier small.

## 8. What to tell an adopter

1. **A `READ` grant hands over the whole project, permanently.** Design your project boundaries around who may
   hold what, because the unit of authorization is also the unit of distribution.
2. **Revocation is forward-looking.** It stops the next checkout and the next commit; it does not recall a copy.
3. **Writes are safe offline** in a way reads are not: nothing is real until an authorized commit lands.
4. **Do not encode policy in roles you invent.** Three cumulative levels are what the system can reason about;
   anything finer is a separate project today, or the model-level proposal later.
5. **Keep the operator set tiny**, and remember it is audited rather than ACL'd.
