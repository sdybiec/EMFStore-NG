# Quotas and tenancy

*For anyone configuring limits on a Vellum deployment, and for anyone deciding which limit is the right one.*

Vellum has **three different mechanisms that refuse work**, and they are routinely confused for one another
because all three produce a rejected request:

| | Asks | Refuses at |
|---|---|---|
| **Rate limiter** | Are requests arriving too fast? | The edge, by request count |
| **Load shedder** | Is this node too busy right now? | The edge, by node state |
| **Quotas** | Has this *subject* written more than its budget? | The commit path, by weighed work |

Only the third weighs *what a commit contains*. The first two are flow control and count requests; a quota counts
operations, which is why a single commit carrying a thousand edits is one request and a thousand units of budget.

[Tenant lifecycle](../tenant-lifecycle.md) is the operator's document for provisioning, suspending and deleting
tenants. This note is about the budget system they sit inside.

---

## 1. Seven scopes, and what each keys on

A quota is a **subject-keyed budget**: a cap on total commits and/or total operations, attributed to *who* or
*what* is writing. The scopes differ only in what the subject is, and the list is worth reading as a list,
because the differences are easy to get backwards:

| Scope | Subject | Answers |
|---|---|---|
| **Identity** | The authenticated user | "How much may Ana write, anywhere?" |
| **Tenant** | The tenant the user resolves to | "How much may this customer write, in total?" |
| **Project** | The project id | "How much may this project grow?" |
| **Branch** | The `(project, branch)` pair | "How much may this experimental line accumulate?" |
| **Role** | The user's role *on that project* | "How much may a WRITER write, as against an ADMIN?" |
| **Window** | The whole repository, per rolling window | "How much may this deployment accept per hour?" |
| **Operation type** | The kind of change | "How much of this may be deletes?" |

Plus one that keys on the *element* rather than the change: a **metamodel-type** budget caps how many operations
may touch elements of a given type — bounding churn on one kind of element independently of another.

Two pairs are worth keeping straight, because their names suggest they are the same axis:

- **Operation type** keys by the *kind of change* (an attribute set, a reference add). **Metamodel type** keys by
  the *kind of element changed*. One is about the verb, the other about the noun.
- **Branch** is the finest scope, keyed on the pair — so branches of one project, and same-named branches of
  different projects, are budgeted independently.

Composites are flattened to their leaves before classification, so a type classifier only ever sees primitive
operations. The classifier is pluggable: the default keys by the operation's class, and a coarser one can fold
related kinds into one bucket.

## 2. Reservation, not a pre-check

Every scope is enforced the same way, and the shape is the interesting part:

```java
reserve(subject, operations)   →  a handle
    …then the commit either lands or does not…
handle.confirm()               //  the commit landed; charge it
handle.cancel()                //  the commit was rejected; charge nothing
```

Two properties fall out, and neither is available from a bare check-then-commit:

**A failed commit consumes no quota.** If a reservation is refused, or the commit is rejected for a stale base, or
validation fails — every held reservation is released. Nothing is charged unless the commit sticks.

**Two concurrent commits for the same subject cannot both slip through.** A bare pre-check is a
time-of-check-to-time-of-use race with the budget as the resource; an atomic reserve is not.

The order matters less than the all-or-nothing behaviour, but for the record the commit path reserves against the
subject scopes first — identity, tenant, project, branch, role — then the repository-wide window, then one
reservation per operation type the commit carries, and finally per metamodel type.

## 3. The window scope is a different kind of budget

Six of the scopes are **cumulative**: a lifetime cap that only goes up. The window scope **resets**, and that
makes it the one that can express throughput rather than total size.

It is not a rate limiter wearing a different hat, and the distinction is worth stating because the two would
otherwise look interchangeable:

> Unlike the edge rate limiter, it **weighs operations** and enforces in the commit path with the same
> reserve/confirm/cancel semantics as every other budget.

One detail in its implementation is the kind that only shows up under concurrency: **each reservation is tied to
the window it was taken in.** If the window rolls before a commit settles, confirming or cancelling adjusts the
old, now-orphaned window — harmlessly — rather than the fresh one. Without that, a slow commit taken in one
window would silently charge its successor, and a deployment at its limit would appear to leak budget across
window boundaries.

## 4. A node that dies mid-commit leaks budget

A reservation is normally confirmed or cancelled. A node that dies between the two does neither, and the held
capacity is never released — **permanently shrinking a cumulative budget** for that subject.

This is only a problem for a durable quota. An in-memory quota loses its reservations on restart, which is
exactly the right behaviour and happens for free; a JDBC quota holds a row that outlives the crash.

So there is a reclaim path an operator invokes once a subject has no commit in flight: it releases any reservation
still held and reports the capacity reclaimed, leaving **committed usage untouched**. The precondition is the
operator's to establish — "no commit in flight" is not something the quota can determine, and a reclaim run
against a live subject would release a reservation that is about to be confirmed.

> **The two-phase protocol that makes a budget race-safe is also what makes it crash-leaky.** Recording the
> reclaim path beside the reservation is the honest version of shipping one.

## 5. Refusals are typed, and say which scope

Each scope has its own exception type, mapped over the transport to `402` with a header naming the scope —
`identity`, `tenant`, `project`, `branch`, `role`, the window, an operation type, a metamodel type — and
reconstructed client-side as the same type.

That matters for the ordinary reason a typed refusal matters anywhere in this codebase: **the remedy differs by
scope and a status code cannot carry it.** "You are over your tenant budget" is a purchasing conversation; "you
are over the per-hour window" is a wait; "you are over the branch budget" means this line of work has grown past
what was allotted. A client that only saw `402` would have to guess, and would guess wrong in a way that reads
as the system being arbitrary.

## 6. The tenant is two different things

This is the piece most likely to cause confusion, because the same word names both:

| | Is |
|---|---|
| **A quota subject** | The key a tenant-scoped budget is charged against, resolved from the authenticated user |
| **A lifecycle object** | Something that is provisioned, suspended, deleted — with its own state, keys and campaigns |

They interact at exactly one point, and it is the interesting one: **suspension is enforced, not merely
recorded.** A suspended tenant's writes are refused, which means the tenant's status has to be visible to every
node that might serve a commit — and the tenant-status store was one of the three found holding that state in an
in-heap map, where "a suspension lapsed on restart and was invisible to every other node."

Two further facts about the lifecycle side, both documented at length in the operator's note and worth naming
here because they constrain the design:

- **Deletion is crypto-shred**, because an append-only history and a deletion request are in tension and erasure
  by overwriting is not available. What that cannot delete is documented as a caveat rather than glossed.
- **Residency** is a separate governance axis with its own registry and its own violation type — where data may
  live, as against how much of it there may be.

## 7. Choosing a limit

1. **Requests arriving too fast?** The rate limiter. It is the only one that counts requests.
2. **This node struggling right now?** The load shedder. It is about node state, not about any subject.
3. **A customer writing more than they bought?** The tenant scope.
4. **One project or branch growing without bound?** The project or branch scope — branch if you want the
   experimental line capped without capping the trunk it came from.
5. **A deployment-wide throughput ceiling?** The window scope, not the rate limiter — the window weighs
   operations, and one commit is not one unit of work.
6. **Worried about a specific kind of change?** Operation type for the verb, metamodel type for the noun.

And one that is not a quota question at all: **if a single hot project is too slow, no budget will help.** That
is the per-project serialisation ceiling, and the lever is batching operations per commit.
