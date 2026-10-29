# The operator surface

*For anyone adding an operator control, and for anyone who will reach for one during an incident.*

[Admin control](../admin-control.md) documents the commands, the CLI, the HTTP routes and the console. This is
about the shape underneath them — and about the failure mode an operator control is uniquely exposed to, which
is that **nobody exercises it until the day it matters.**

---

## 1. One API, several bindings

There is one operator API. The CLI drives it, the admin HTTP routes drive it, the console drives the routes, and
an embedder can drive it directly.

That is not layering for its own sake. A control surface with four independent implementations acquires four
slightly different behaviours, and the one an operator reaches for at 3am is whichever they happened to learn.
Keeping the bindings thin means a command means the same thing however it is invoked — and it means a new
control is added once.

## 2. Three invariants every command holds

Every call, without exception:

1. **Resolves the session.**
2. **Checks the server-operator role** — a flat username set, deliberately separate from project ACLs. A project
   admin administers a project; an operator administers the node. (Why those are separate tiers is in
   [what access control protects](what-access-control-protects.md).)
3. **Records an audit event.**

The third is what makes the tier trustworthy rather than merely gated. Privileged actions that leave no trace
are indistinguishable from privileged actions nobody took — and the operator tier is precisely where that
distinction has to survive an argument months later.

**The audit trail's durability follows the deployment.** The default log is node-local and lost on restart; the
database-backed one is append-only and fleet-wide, so an action recorded on any node is visible from every node
and survives a bounce. That is the same in-memory-versus-durable split every other shared seam has, and it is
subject to the same standing question: *if someone wrote an in-memory implementation, does it survive a
restart?*

## 3. An unwired subsystem is refused, not ignored

A deployment need not wire every subsystem. A command against one it did not wire is **refused** — over HTTP,
a `501` — rather than quietly doing nothing.

This is the operations-side instance of a rule that recurs across this codebase: the dangerous outcome is not an
error, it is a success that did not happen.

> An operator who drains a node and is told "done" by a server with no node-health wired has been given a
> falsehood at the exact moment they are least able to check it.

Refusal costs one status code. Silence costs an incident.

## 4. The defect an operator control is uniquely exposed to

This is the part worth the note.

A control is written. A unit test constructs it directly and passes. A checklist row cites both and is ticked.
**The control is never wired into the shipped server.**

> The passing test and the unreachable component are the same observation. A unit test brings its own subject,
> so it is green whether or not anything else in the system ever calls the class. No amount of testing the
> control detects that the control is not installed.

Ordinary features are protected from this by use: a feature nobody wired is a feature somebody notices. An
operator control has no such protection, because its whole purpose is to sit unused until an emergency — and the
emergency is a bad time to discover it was never connected.

This is not hypothetical. A residency check was documented as "called before serving a tenant", carried a sample
call in its own prose, and **was called by nothing.**

### The guard, and why its exclusions are the interesting part

The answer is a reachability check: every production class the readiness checklist names as evidence must be
named, *as code*, by at least one other production file — or be listed with a reason.

Three exclusions were each forced by a false pass or a false finding, and they generalise past this repository:

| Not a reference | Because |
|---|---|
| **A comment** | A `{@link}` in a sibling's javadoc is a description, not a wire. Every one of the classes this found beyond the first measurement was mentioned in production files *only* from javadoc |
| **A string literal** | One class passed on the strength of an HTTP header whose spelling happened to match its name — a coincidence, not a call |
| **An import** | An import exists to satisfy a `{@link}` as readily as a call |

Each exclusion narrows what counts as evidence, and each was added because the wider definition produced a green
that meant nothing. **A reachability check is only as good as its definition of "reached",** and the natural
definitions are all too generous.

### The same defect one level down, where the class-level check cannot see it

That check decides whether a *class* is reached. It has a second limit, which went unstated until something
demonstrated it: **a class that is plainly reached can still be half-wired.** `AdminHttpServer` is constructed
on every launch, so it passes by any measure — and its `withAllowedOrigins` had no production caller at all, so
a launched node's admin CORS was dead. An empty allowlist makes the CORS branch return before writing a header,
which from a browser is indistinguishable from a port that does no CORS, and the cross-node console that
allowlist exists for is precisely a browser on another origin.

Two tests were green over the gap, each covering its own side of a wire that was not there: one checked the
*parse* of the configuration key, the other checked the *enforcement* by constructing the server and calling
the setter itself. Neither is wrong. **The question worth asking is never "is this control correct" but "where
does its output go".**

So there is a second guard at method granularity, over the setters of every class the composition root builds.
Writing it taught the inverse of the table above — the things that **are** references, each of which a naive
scan reports as a dead control:

| Also a reference | Because |
|---|---|
| **A call through a supertype** | `delegate.setContainment(...)` on a field typed at the interface, or `engine.provider().setContainment(...)` where the receiver is a *method return*, is as much a wire as a call on the concrete class. Resolving receivers only at the concrete type reported 26 of 36 void setters as dead; with supertypes and return types it is 1 of 36 |
| **A method reference** | `parsePairs(...).forEach(residency::pin)` is the one production path that establishes a residency pin, and a scan for `.pin(` called it dead — on the same class whose `requireServable` motivated the class-level check above, which is a memorable way to be wrong |
| **A reflective dispatch** | `SessionScopedRepository.setDeclaration` has no Java caller and never will: Hessian serves the bare interface by reflection, so the only caller arrives over the wire. For every reflectively dispatched interface, "no production caller" is the correct and expected state |

The first table prevents false passes; this one prevents false findings. A check that produces three false
positives for every real one is retired by its readers, which is the same outcome as not having it.

**And a method-granularity check still cannot prove the effect.** It decides that some production file turns the
knob, not that a launched node turns it, and a setter wired with a value that cannot matter satisfies it exactly
as a real wire does. The companion to each such guard is a behavioural test through the composition root — for
the allowlist, a launched node asked on both ports with the same `Origin`; for a tracer, a commit whose trace is
read back from the live `/metrics` scrape.

## 5. Two ports, one composition root

A node boots both ports from one configuration: the client-facing repository transport, and the internal
operator surface. Keeping the admin port internal-only is a deployment instruction, not a security boundary in
itself — the operator role is the boundary.

Assembling both in one place is what makes them cohere, and the two examples are worth knowing because they are
what a split composition root would silently lose:

- The admin surface **reconciles the very quota instances the commit path enforces** — not a second view of
  them. A separately-wired admin surface would reconcile a different object and report success against nothing.
- Node drain triggered on the admin port **gates commits on the repository port through one shared health
  object**. Two health objects would mean a drained node that keeps accepting writes.

Both are the same shape: a control that operates on a *copy* of the thing it appears to operate on.

**One composition root is necessary and not sufficient, which this section used to imply.** The two examples
above are what a *split* root would lose, and they are correct — but a single root still has to hand each
setting to both ports, and one line is all it takes not to. `vellum.allowed-origins` was parsed once, validated
once, and passed to the repository server and to nothing else; the admin port's setter existed, was tested, and
had no caller. The divergence the examples warn about happened with the root already unified, because cohering
the *objects* is a different thing from reaching every *port* with the configuration.

What catches this is not the composition root's existence but asking both ports the same question in one test.
That is also how the asymmetry was found: every check in the area had looked at one port.

## 6. Adding an operator control

1. **Add it to the one API.** The bindings stay thin, and it appears in all of them.
2. **Make it refuse when unwired**, with a status that says so.
3. **Audit it.** Every privileged action, no exceptions — the trail is the tier's whole claim.
4. **Wire it in the composition root**, on the *same instance* the enforcing path uses, not a fresh one.
5. **Prove it is reached** — not that a test could construct it. A control that exists and is not installed
   passes every test you would think to write for it.
6. **Decide the durability of anything it records**, and say so. An in-memory audit log is a real choice for a
   single node and a silent one for a fleet.
