# Server topologies

*For anyone choosing the shape of a Vellum deployment, before choosing its size.*

[Deployment](../deployment.md) covers the artifacts — the OpenAPI document, the HTTP provider, the container
image, the Helm chart. [Sizing and tuning](deployment-sizing-and-tuning.md) covers the dials once you have
chosen. This note is the step between them: **what shapes a deployment can take, and what each one gives up.**

The shapes are not a ladder from worse to better. Each answers a different question, and two of them exist
precisely so that nobody has to stand up a real server to get started.

---

## 1. Four shapes

| Shape | Durable | Multi-user | Exists for |
|---|---|---|---|
| **In-process service** | no | no | A test or a tool that needs versioning, not a server |
| **Local server** | no | loopback only | Trying Vellum, writing tests, and a single user's desktop |
| **Single node** | yes | yes | Almost every real deployment |
| **Fleet** | yes | yes | Availability — and, for the right workload, throughput |

The interesting content is in the boundaries between them, and each boundary is crossed for one specific reason.

## 2. In-process, and why it is not a degenerate server

The bare service is versioning without a wire: commit, update, merge, history, all in one JVM with no transport,
no session and no ACL. It is the substrate the torture harness's fastest tier runs on, and the one a library
embedding Vellum can use without deploying anything.

What it lacks is not "production features" in general — it lacks **anything that is about more than one
process**. No authentication, because there is no second party; no locks that outlive the JVM; no coordination,
because there is nothing to coordinate with.

## 3. Local server: composition as a product decision

Standing up anything past the bare service otherwise means composing a secured service, a session manager, an
authentication strategy, an authorization strategy, an HTTP server, a blob store and a notification transport by
hand. That is seven collaborators for a demo.

So there is a one-line builder that does the composition with safe defaults: secured with session auth and ACLs,
carrying a blob store so attachments work and a notification transport so auto-update works, on an ephemeral
loopback port.

> It is non-durable — everything lives in memory and is gone on close — which is **exactly right for a demo or a
> test, and deliberately wrong for production.**

Two things about that are worth generalising:

- **The convenience layer is honest about what it is.** It does not quietly become durable if you point it at a
  directory. A different assembler exists for production, and the split is the documentation.
- **It exercises the wire.** A local server hands back a real HTTP client, so a test written against it goes
  through the transport rather than around it. A convenience harness that bypassed the wire would be testing a
  path nobody runs.

The desktop's bundled single-user server is the same shape with a lifecycle attached — a child process with a
shutdown hook as a last-resort backstop, because the orderly stop path cannot run if the application does not
close cleanly.

## 4. The provider choice, which decides a feature

One configuration key picks between two interchangeable HTTP providers with the same routing, streaming, TLS
rotation and app-layer protections. Only the socket layer differs — but one of those differences is not a
performance detail:

| | Jetty | JDK |
|---|---|---|
| HTTP versions | HTTP/2 and HTTP/1.1 | HTTP/1.1 |
| Idle timeout | Real, per connection | A coarse process-global |
| TLS rotation | Zero-downtime | — |
| **WebSocket presence** | **yes** | **no** |

**Presence is a Jetty feature.** A deployment on the JDK host is not a slower deployment with presence — it is a
deployment without presence, and a client is expected to discover that by probing rather than by configuration.

The default resolves against the classpath: use Jetty when its jars are present, else fall back to the JDK host.
That default is doing real work in both directions — a normal server deployment gets Jetty automatically, and a
lean embed that ships no Jetty jars **boots on the JDK host instead of failing**.

> The extra dependencies are `provided`, so the JDK-only core never pulls them in. That is what makes the
> fallback a design rather than an apology: the lean case is a supported shape, not a broken one.

## 5. Single node, and what durability actually requires

The step from local to single node is the step to a real datastore, and it is where one setting stops being
tuning and becomes correctness: a file-backed H2 must be configured to write synchronously. That is documented
as a rule rather than a knob for exactly that reason, and a guard fails the build when a documented URL omits it.

Everything else about a single node is ordinary. One process, one datastore, in-heap coordination — because
there is nothing to coordinate *with*, the single node uses in-memory implementations of several seams and is
correct doing so.

## 6. Fleet: the seams that must become shared

A fleet is not "the same server, twice". Crossing that boundary converts a specific list of things from
node-local state into shared state, and the list is worth reading because it is exactly the set of things that
would otherwise be silently per-node:

- the **commit coordinator** and its **idempotency tokens** — so cross-node commits serialise and a retry is
  deduplicated wherever it lands;
- the **sync lock** — so a lock taken on one node is honoured on the others;
- **sessions** and **ACLs** — so a login or a grant on one node is real on all of them;
- **tags** and **tenant status** — so a label or a suspension is not a property of the node that served the call;
- every **quota** scope — so a budget is a budget rather than a budget per node.

**Each one of those is a store that has an in-memory implementation and a JDBC one**, and choosing a fleet means
choosing the second everywhere. The pattern is uniform on purpose: that uniformity is what let a later check ask
*every* seam whether it survives a restart, which is how three stores were found that had quietly never grown a
durable half.

### What a fleet buys, and what it does not

> **Adding nodes buys availability, not commit capacity.**

Across 1 to 16 nodes with everything else fixed, throughput was flat and connection demand unchanged. All nodes
serialise on the same per-project row, so **a hot project has a ceiling that fleet width does not raise.**

Different projects take different rows and do proceed in parallel — so spreading load across projects is what
scales, and the way to make one hot project faster is to batch more operations per commit rather than to add
machines.

That is the single most common sizing mistake this design invites, which is why it is stated here in the
topology note as well as in the sizing one: **the shape you choose for redundancy will not solve a throughput
problem.**

## 7. Choosing

1. **Embedding Vellum in a tool?** In-process. Add a wire only when a second process needs one.
2. **Writing a test, or a demo?** Local server — and get the wire exercised for free.
3. **One team, one machine?** Single node. Set the durable-write flag, and pick the provider by whether you want
   presence.
4. **Need to survive a node dying?** Fleet — and convert every listed seam, not the ones that look important.
5. **Need one project to commit faster?** None of the above. Batch operations per commit.
