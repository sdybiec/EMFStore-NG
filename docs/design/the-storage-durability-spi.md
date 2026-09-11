# The storage-durability SPI

*A two-method seam, what each method's shape is protecting, and the question that decides how a missing provider
should behave.*

[The forcing filesystem](the-forcing-filesystem.md) is the mechanism that makes H2 survive a power cut.
`StorageDurability` is the seam it plugs into. This note is about the seam — which is the part that will still
be here when the mechanism is replaced.

---

## 1. The seam exists to protect a portability claim

Interposing on H2's storage SPI means **compiling against H2**. `repository-server` deliberately does not: its
pom carries H2 at *runtime* scope with a comment saying the code touches only `java.sql`, because the same
module also serves PostgreSQL.

That is a real invariant and nothing was guarding it. Adding one H2 import to the server would not have broken a
build, failed a test, or changed a behaviour — PostgreSQL would have gone on working, and the claim would simply
have stopped being true.

> **A dependency is the quietest place for an architectural commitment to die.** There is no failing assertion
> for "this module became engine-specific"; there is only a line in a pom that nobody re-reads.

So the mechanism lives in `repository-h2` and the server sees an interface. The same shape the Hessian transport
uses, for the same reason — and the boundary is now checkable: H2 is compile-visible in exactly one production
module, and the launcher names no H2 type.

## 2. Two methods, and why the second returns a URL

```java
boolean supports(String jdbcUrl);
String  enableFor(String jdbcUrl);
```

`enableFor` installs whatever the engine needs **and returns the URL to connect with**. The obvious alternative
is `void install()`, and returning the URL is better for two reasons that only became clear later.

**It makes the effect visible.** A method whose entire result is a global side effect can only be tested by
observing something else. Returning the rewritten URL means a test can assert what changed, and a launcher can
log it.

**It generalises past filesystem interposition.** H2's remedy happens to be a `FilePath` scheme, so the rewrite
is a prefix. But SQLite's equivalent is `PRAGMA synchronous=FULL`, which is a *connection* setting expressed as
a URL parameter — not a filesystem at all. The same signature carries both. Had the seam been `install()`, it
would have encoded H2's particular remedy into the interface and the second provider would have had to break it.

> The seam was designed around one implementation, which is the usual way to get an interface wrong. It survives
> a second only because the return type describes **what the caller needs** rather than what the provider did.

## 3. Why `supports` has to be narrow

A provider that claims a URL it cannot actually help is worse than no provider at all. It satisfies the
resolution below, reports success, and forces nothing — and the deployment now has a durability setting that is
enabled, unexercised, and indistinguishable from a working one.

So the H2 provider claims `jdbc:h2:file:` and nothing else. Not in-memory H2 (nothing to fsync), not
`jdbc:h2:tcp:` (a server whose storage is its own business). **The temptation to be generous is exactly
backwards**: breadth in a `supports` method converts a loud failure into a silent one.

## 4. Absence: the house rule, and the question behind it

Four SPIs in this repository are discovered by `ServiceLoader`. It is worth seeing what each does when nothing
is found, because the answers are not the same and the difference is principled:

| SPI | Missing provider |
|---|---|
| `RemoteEndpointProvider` | throws, naming the artifact |
| `EmbeddedServerProvider` | throws, naming the artifact |
| `MetamodelBindingProvider` | returns **empty** — the caller decides |
| `StorageDurability` | throws, naming the artifact |

The rule is not "SPIs should throw". It is:

> **The right response to a missing provider is decided by whether its absence is observable.**

For the transports, absence is self-evident within seconds: no port opens, no protocol connects. Throwing is a
better error message rather than a different outcome. For metamodel bindings, absence is a *modelled* state — a
project with no binding is a real and supported condition, and [managing metamodels](managing-metamodels.md)
treats it as such, so an `Optional` is the honest return.

Durability is the one where the outcome actually diverges. A node with no provider **runs perfectly**: it
starts, serves, acknowledges commits, and passes every check anyone would think to run. The divergence shows up
once, later, on a power cut. So this SPI throws — not to be strict, but because it is the only one of the four
where falling back would look like success.

> A durability setting that can be silently ignored is worse than one that does not exist, because it also
> removes the operator's reason to look for the problem.

## 5. Idempotence is part of the contract, not an implementation detail

A launcher that assembles two nodes in one JVM calls `enableFor` twice. Without a guard the second URL becomes
`vellumsync:vellumsync:/path` — a scheme that does not exist.

The shape of that failure is why it belongs in the contract rather than in one provider's code: **it fails at
the second node only**. A single-node deployment, every test that starts one server, and every developer laptop
are all fine. It is a defect that reaches production by construction, so the interface says the requirement out
loud and the provider is tested for it in both halves — registration and rewriting.

## 6. What it deliberately does not model

There is no durability *level*. No `Level.GROUP_COMMIT`, no interval, no bounded-loss-window option — the seam
is binary, on or off.

That is not simplification for its own sake. Group commit requires knowing where a commit ends, and the layer a
provider interposes on cannot see one; a timer-based batch would just reproduce `WRITE_DELAY`, which is the
thing being escaped. The reasoning is [the forcing filesystem](the-forcing-filesystem.md) §5.

> **An interface that offers an option no implementation can deliver is a promise made by its author and kept by
> nobody.** The seam is binary because the space beneath it is binary, and widening it later is much easier than
> withdrawing an option somebody configured.

## 7. An edge the current design gets wrong

Setting `vellum.db.force-writes=true` against a **PostgreSQL** URL makes the node **refuse to start**, because
no provider claims it. Verified, not inferred.

That is the wrong answer. PostgreSQL's default `synchronous_commit` already fsyncs WAL before acknowledging, so
the operator is asking for a guarantee they already have — and a configuration shared between an H2 development
box and a PostgreSQL production one is an ordinary arrangement, not an exotic one.

The bug is in the vocabulary. `supports` conflates two different negatives:

| | Meaning | Right response |
|---|---|---|
| **No provider** | Nothing here can force writes | Refuse — §4 |
| **Already durable** | The engine does this itself | Proceed, and say so |

The current interface can only express the first, so the second is answered as though it were the first. The fix
is a third answer rather than a wider `supports` — widening it would reintroduce §3's silent no-op, since a
provider that claimed PostgreSQL and did nothing is exactly what a provider that claimed PostgreSQL *because it
needs nothing* would look like from the outside.

**Recorded rather than quietly patched**, because it is a change to the seam's vocabulary and the note is where
that argument belongs.

## 8. If you are adding a provider

1. **Claim narrowly.** If you cannot force writes for a URL, do not claim it — a silent no-op is the failure
   mode this whole seam is arranged against.
2. **Be idempotent in both halves**, registration and rewriting, and test the second call rather than assuming
   it.
3. **Return the URL the caller should use**, even if your remedy is not a URL change, so the effect stays
   visible.
4. **Expose whether you are engaged**, not just installed. The H2 provider counts forced writes for this reason:
   *configured* and *working* must be distinguishable without a power cut.
5. **Do not add a durability level** until the layer beneath you can express one.
6. **Say what you do not cover.** A lying disk cache defeats every provider here equally, and a seam that does
   not name its own boundary invites the belief that it has none.
