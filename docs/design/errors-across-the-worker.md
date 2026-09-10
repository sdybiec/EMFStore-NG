# Errors across the worker boundary

*For developers writing `catch` blocks against the browser SDK, and for the teams reading the reports those
blocks produce.*

Every workspace verb in the browser runs in a Web Worker. Until recently an error thrown there arrived on the
main thread as a bare `Error` carrying only a name and a message — so **every `instanceof` check against it was
false**, and every field the class carried was gone. This note is about how that happened, why nothing caught
it, and what crosses now.

---

## 1. What was wrong

`postMessage` structured-clones its payload, and **a clone of an error is not an instance of its class**: the
prototype does not travel. The RPC seam did the only thing it could with what it had — rebuilt an `Error` and
copied the name onto it — and what was missing was never that the code was wrong, but that anything more had
ever been asked of it.

The cost is not cosmetic. The whole point of a typed refusal is that an application branches on the class rather
than matching a message:

```ts
catch (error) {
  if (error instanceof LeaseExpiredError) { /* never ran */ }
}
```

A `LeaseExpiredError` that arrives as an `Error` named `"LeaseExpiredError"` cannot be told from a lock someone
else holds without parsing prose — which is exactly what the types exist to avoid. And the fields that made the
difference actionable went with it: a conflict's reason, a lock's remaining lease, a lost lease's elapsed time,
the correlation id.

## 2. Why nothing caught it

Every test of the locked path drives `WorkspaceHost` **directly**, in-process, where the error object never
crosses anything and `instanceof` works exactly as written. `WorkspaceFacade` — the only surface an application
actually holds — is on the far side of that boundary.

> The tests were green, the types were right, and the two facts were about different objects.

There was also a written admission, which is the part worth dwelling on. `WorkspaceBusyError`'s own
documentation used to say it *"survives the worker boundary by name, which the worker→main handshake
preserves"*. That is true, and it was phrased as a reassurance. The workspace is opened **in** the worker, so
the web cookbook's single-writer recipe — which catches that error with `instanceof` — could never have matched
in production. A limitation had been noticed, written down, and filed as a feature.

## 3. What crosses now

An error is flattened to a **wire form** carrying the class by name plus the fields it adds, and rebuilt on
arrival.

| Field | Carries |
|---|---|
| `name` | the class, which is what the rebuild keys on |
| `message` | as before |
| `status` | the HTTP status the class was built with |
| `correlationId` | the server's `X-Correlation-Id`, for cross-referencing server logs |
| `extra` | the fields that class adds — a conflict's `reason`, a lock's `retryAfterSeconds`, a lost lease's `heldForMillis`, a quota's `scope` |

So the branch an application wants to write works:

```ts
catch (error) {
  if (error instanceof LeaseExpiredError)    { /* redo the sync */ }
  if (error instanceof LockUnavailableError) { /* someone else is saving; wait */ }
  throw error;                               // not contention — an outage, or a bug
}
```

## 4. Why a registry table rather than a chain of checks

The mapping is **data**: one entry per class, saying how to read its extra fields and how to rebuild it. It
would have been shorter as an `instanceof` ladder, and that would have been the wrong shape.

Because it is a table, a test can assert that **every exported error subclass has an entry**. That matters more
than it sounds, because of how forgetting fails:

> An unregistered class still crosses — as a plain `Error` with the right name, which is exactly the old
> behaviour. Nothing throws, nothing logs, and the defect surfaces as an `instanceof` that quietly never
> matches, in someone's application, months after the class was added.

A failure mode invisible at the throw site is the kind that needs a guard rather than a convention.

## 5. Two things deliberately unchanged

**A failure that is not a Vellum error stays one.** A `TypeError` from a bug revives as a plain `Error`, not as
the nearest Vellum type. Reviving it would make `instanceof VellumError` a lie and turn a crash into something
that reads as a server refusal.

**An unrecognised name falls back rather than throwing.** A main thread running an older bundle than its worker
gets a less useful error instead of a broken one — the right failure for a version skew nobody planned.

## 6. What it does not do

This is not a general serializer for the RPC seam. Only the fields in the table cross; anything else a class
holds — a `cause`, a captured object — does not, and should not be relied on across the boundary.

## 7. For the people reading the reports

The practical change on the operations side is that **`correlationId` now survives the crossing**. A browser
error report that reaches you from an application's `catch` block can carry the same correlation id the server
logged, so a user-visible failure and its server-side trace can be joined. Before, the id existed on the server
and was discarded four frames from where a support ticket gets written.
