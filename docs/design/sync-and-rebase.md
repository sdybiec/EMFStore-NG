# Sync, and the rebase loop

*For anyone writing a push, and for anyone who has wondered why the loop commits before it updates.*

Pushing local edits to a server someone else is also writing to is one loop with four decisions in it:

1. What order to try things in.
2. What to redo when the server says no.
3. How long to wait before trying again.
4. What to do when the two sides genuinely disagree.

Decision 3 is [the waiting policy](sync-retry-backoff.md); decision 4 is [the conflict
inbox](the-conflict-inbox.md). This note is about 1 and 2 — which turn out to be the ones where a reasonable
implementation is wrong in ways nothing reports.

---

## 1. What a rebase actually does

The merge is operation-based and has two phases.

**Phase 1 — decisions.** Hard conflicts between local pending and incoming operations are grouped into connected
components of the conflict graph; soft conflicts are auto-merged.

**Phase 2 — rerecording.** Once the policy has resolved each decision, the workspace is **rewound** (local
pending reversed), the incoming operations are applied, and the kept local operations are re-applied on top. The
rerecorded operations become the new pending list.

Two details in that sequence carry more weight than their length suggests:

- **Rejected operations drop transitively.** A local operation that *requires* a rejected one goes with it.
  Keeping it would leave a pending list that cannot apply.
- **The incoming span must be the server's exact base→head sequence.** Replaying something equivalent-but-different
  is not sufficient: a rebased commit can carry an index-bearing operation whose recorded index no longer matches
  the state it lands on.

## 2. Phase 2b, and why the rebased package must be server-valid

There is a third phase, and it exists because **a delete is authoritative across elements**.

After rerecording, any reference left naming an element the merge deleted is scrubbed, and a kept local delete
that the incoming span already applied is dropped.

> This keeps the merged pending a **server-valid, dangling-free** change package — so the rebased commit is
> accepted, and every replica converges to the same referentially-consistent state.

That is the join between the client's merge and the server's trust boundary. The server validates every package
against the base ([what access control protects](what-access-control-protects.md) §1 has the list), so a merge
that produced a *correct-looking* pending list with a dangling reference would rebase cleanly and then be
refused at commit — with the client having no idea why. Phase 2b is what stops the two components disagreeing
about what a valid package is.

On abort, the workspace is left untouched.

## 3. Commit first

The loop commits **before** it updates, and this is the decision most likely to be reversed by someone
simplifying it.

The intuition for update-then-commit is good: reconcile with the world, then publish. It is right for "bring me
up to date and then save", and it is **wrong as a recovery path**, which is the case that matters.

Consider a commit whose acknowledgement was lost — the request arrived, the server committed, the reply never
came back. On reopen the client has pending operations and a base the server has already moved past.

| Order | What happens |
|---|---|
| **Commit first** | The commit is refused as stale *or* deduplicated by the durable idempotency token. Either way the token settles our own already-committed change **before** anything re-merges |
| **Update first** | The update applies our own committed change onto our local state, *then* the pending is re-applied on top — double-applying anything the algebra cannot absorb |

The failure is not universal, which is what makes it dangerous. An idempotent operation — an attribute set —
survives update-first, because re-applying it is a no-op. A **bag add** does not: re-applying it legitimately
appends the value again, because that is correct for two *different* actors. So update-then-commit recovery
works in testing and corrupts a multi-valued feature in production.

> Committing first is what makes recovery exactly-once, because the token deduplicates before an update could
> double-apply.

Hence the loop's shape, and hence the rule that a client's recovery path must not be the ordinary
update-then-commit sync.

## 4. Not every refusal wants an update

This is the second place a reasonable implementation goes wrong, and it is invisible because the wrong behaviour
still terminates.

A refused commit is not one thing. The loop branches on *why*:

| Refusal | Head moved? | The remedy |
|---|---|---|
| **Stale base** | Yes | Update, re-merge, retry — the ordinary case |
| **Locked** | **No** | Only the wait helps. Another client holds the project's sync lock; updating is a round trip that returns *up-to-date* and changes nothing |
| **Already exists**, **last admin** | Not contention at all | Propagate. No amount of waiting or updating resolves either |
| **Untagged conflict** | Unknown | Treated as a stale base — wasteful if it was not, but never wrong |

Three observations about that table:

**A loop that updates on every refusal spins on a lock.** Each attempt makes a round trip that cannot change the
answer, which looks like progress in a log and is not.

**A loop that retries everything never surfaces a real error.** "Already exists" and "last admin" are answers,
not contention; retrying them converts a clear failure into a timeout.

**The unknown case has a deliberate default.** Treating an untagged conflict as a stale base costs a wasted
round trip when it was not one, and never produces a wrong outcome. That asymmetry is why it is the default
rather than an error — and it only works because the *other* refusals are tagged, which is a property of the
transport the loop depends on. ([Name the type, don't map a category.](what-access-control-protects.md))

## 5. Three policies, three owners

The loop deliberately does not decide everything:

| | Decides | Belongs to |
|---|---|---|
| **Merge policy** | Which side wins a conflict | The application — it is a product question |
| **Retry policy** | How long to keep trying, and how long to wait | The **caller** — a background agent can afford a long deadline where an interactive save cannot, and a single-writer project needs neither |
| **The loop** | The order, and what to redo per refusal reason | The SDK — because these are the two nobody gets right by intuition |

Keeping the retry shape out of the merge policy matters more than it looks. They are frequently conflated — both
are "what should happen when this does not go smoothly" — and they have different owners, different lifetimes and
different right answers.

## 6. Outcomes a caller must handle

- **Committed** — the new head version.
- **Nothing to commit** — nothing was pending; the current base is returned rather than an error.
- **Rejected** — handled internally by update-and-retry, unless the policy declined to resolve a hard conflict,
  in which case the caller gets the live inbox.
- **Invalid** — the package was structurally refused. Not contention, and not retryable: something produced a
  package the server will never accept, and the violations say what.

The split between *rejected* and *invalid* is the one to preserve in any reimplementation. One is "try again";
the other is "this will never work" — and a loop that retries the second is a loop that hangs on a bug.

## 7. If you are writing one

1. **Commit first.** Especially in the recovery path.
2. **Branch on the refusal reason.** Update only when the head actually moved.
3. **Let non-contention errors propagate** rather than retrying them into a timeout.
4. **Re-read head between attempts** — a refused optimistic commit is only worth retrying against the head that
   refused it.
5. **Wait between attempts**, with jitter, on a wall-clock deadline. The reasons are measured, and they are in
   [the waiting policy](sync-retry-backoff.md).
6. **Keep the retry shape separate from the merge policy**, and let the caller choose it.
