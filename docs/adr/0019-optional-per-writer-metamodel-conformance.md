# ADR 0019 — Optional metamodel conformance, decided per writer, accepting and flagging by default

- **Status:** **Accepted — all six slices built.** Slice 1 is the decision layer: the postures, the per-writer
  policy seam, the accept-and-flag path, its report and its counters. **Slice 2 makes it reachable** — an
  `EcoreConformance` factory reconstructs a validator from a project's stored `.ecore`, so a governed Ecore
  project is now enforced end to end (§7). Building it exposed a defect in the artifact path that had been
  latent since ADR 0008 Option B: `EmfMetamodels` wrote `.ecore` bytes that could not be read back with their
  inheritance intact, and this slice was the first code ever to read one (§6). Slice 3 then audited what a governed validation
  actually reads, and found two defect classes rather than one — the promoting read it was written for, and a
  *mutating* one nobody had named, including one instance in production code outside this ADR's scope (§7).
  Slice 4 made the proven-base marker durable and, more to the point, made it carry a proof of
  *what* proved it — a stored claim outlives the process that qualified it. **Slice 5 takes `FLAG`'s cost off
  the committing thread**, which is what makes the default posture cheap rather than merely non-refusing, at the
  price of a report that is a lower bound until its backlog drains (§7). **Slice 6 closes the client half** —
  the browser runs the *server's own* validator over a data projection of the metamodel, and any client can ask
  "would this be accepted?" before it pushes. Building it moved the rules out of the EMF module, which is what
  makes one implementation serve both runtimes, and its mutation run found an encoding that reshuffled itself on
  every JVM (§7). **All six slices are built.**

  *This headline read "slices 1, 2, 3 and 4 built" while the sentence immediately above said all six, and while
  slices 5 and 6 were described as built two lines apart from it and their findings written up in §7. It is the
  "change both halves or neither" failure CLAUDE.md records against hand-maintained counts, in the one place a
  status line is read first and read alone — and `docs/adr/README.md`'s row for this record had it right the
  whole time, which is the direction nobody thinks to check. Nothing guards it: `AdrIndexTest` reconciles the
  index against the record's phases, not a record's summary against its own body, and no cheap check does.*
- **Date:** 2026-10-16
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0013](0013-enforcing-the-rubric-grammar.md) (the reusable validator, the five enforcement seams,
  the incremental-validation contract, and the **merge-horizon rule** this ADR leans on),
  [ADR 0008](0008-framework-neutral-model-mapper-seam.md) (the stored metamodel artifact and the per-project
  metamodel id, which is what a writer declares),
  [ADR 0012](0012-emfjson-shape-and-rubric-json-metamodel.md) (Rubric — the metamodel family a non-EMF client would
  use),
  [ADR 0015](0015-vellum-in-the-browser-offline-first-spas.md) (the browser client tier, where the client-side half
  of this question has its one real gap),
  [ADR 0017](0017-snapshots-without-a-resident-project.md) (§4.4 — the promotion constraint, which decides what a
  server-side validator is allowed to touch),
  [`docs/design/scoping-an-ecore-conformance-validator.md`](../design/scoping-an-ecore-conformance-validator.md)
  (§10's decision and §10's *trigger*, which is what this ADR answers),
  `ResolvesPerCommitBenchmarkTest` (what a governed commit costs),
  spec [§14.1](../EMFStore-NG-Specification.md) (the trust boundary this sits in).

---

## 1. Context: the trigger in §10, arriving as a question rather than an incident

Two weeks ago the adoption question for conformance-per-commit was settled as **no**, for a stated reason:
Sonoteca has exactly one writer, it is EMF generated code, and most non-conformance is therefore not
*representable* rather than merely not *detected*. That decision wrote down the condition under which it flips —
"adopt the scope above when a writer that is not this build can commit", naming an HTTP endpoint for scripted
importers, product builds of different vintages, and hand-written repair tools.

The question this ADR answers is that trigger, asked prospectively: a future client that is not this build — the
example given was *a React SPA over Rubric rather than Ecore* — would be an untrusted writer to the same stored
model, and a developer connecting a metamodel to their models should be able to choose what the repository does
about compliance. Server side, client side, or both; and **optional on both sides**.

So the shape of the question is not "should Vellum enforce metamodels". It is **what the choices are, who makes
them, and at what granularity** — because the cost is real (31 resolves against 2 over 30 commits, and 4.5× the
garbage per commit, `ResolvesPerCommitBenchmarkTest`) and, as the request put it, that trade is the developer's to
decide.

### What was already built, which changes the question

Most of the mechanism exists. ADR 0013 built five seams, and four of them are client-side:

| Seam | Posture | Where |
|---|---|---|
| `RubricEditor` | reject the edit | client, edit time |
| `RubricNormalizer` (in `RubricProjectLift`) | repair | client, ingress |
| `SynchronizationController.withPreCommitValidator` | reject, pre-share | client, pre-commit |
| `RepositoryService.withConformance` / `withConformanceFactory` | reject | **server**, opt-in per project |
| `ModelValidator.validate(resulting, change)` + a `lastConformant` proof marker | — | server, incremental |

What was missing was not enforcement. It was **choice**: the server's single switch was *validate and reject, or
nothing*, chosen per project by whether a validator could be built at all. A mixed fleet — one writer whose
generated API makes non-conformance unrepresentable, one hand-written client where none of that holds, committing
to the same project — had to be answered once for both: pay for the trusted writer, or trust the untrusted one.

## 2. Decision

**1. Three postures, not a boolean.** `ConformancePosture` is `OFF` (do not validate), `FLAG` (validate and
record, never refuse) and `REJECT` (validate and refuse, no state change — what ADR 0013 built). "Enforce the
metamodel" is two separable decisions — whether to *look*, and whether to *refuse* — and a developer adopting
governance usually wants the first before the second.

**2. The posture is chosen per writer.** `ConformancePolicy.postureFor(WriterIdentity, String projectId)`, asked
once per commit, installed with `RepositoryService.withConformancePolicy`. Per writer because that is the
granularity the mixed-fleet case actually has (§4). The server stays metamodel-agnostic *and* policy-agnostic: it
asks the question and acts on the answer.

**3. `FLAG` is the default**, and for two reasons rather than one. The obvious one is that an accepted commit
cannot lose a writer's work, so the safe default for a feature a developer has not configured is to observe. The
load-bearing one is ADR 0013's own rule: *a reject at or after the merge boundary is unsafe — if one replica's
rebased state validates and another's does not, they diverge or a client wedges.* **The server commit seam is at
that boundary.** `FLAG` is the posture that rule permits unconditionally; `REJECT` is the one that additionally
needs the writer population uniform enough for every replica to refuse identically. Choosing accept-and-flag as
the default is therefore not only the gentler option — it is the one that stops the server's own posture from
contradicting the ADR that defined it.

**4. A flagged commit is validated *after* the version is appended.** This is the whole of the posture and not an
implementation detail: once the version exists, no verdict the validator reaches can refuse it, and a validator
that throws cannot take a commit down with it. It is still on the committing thread — **flagging removes the
refusal, not the cost** (§3).

**5. What a flagged violation produces.** A `ConformanceFinding` — project, branch, **the version id**, the
writer, the violations — into a bounded in-memory `ConformanceReport` (50 per project, counting what it dropped),
with a `Listener` seam for an embedder that wants to persist or forward them, plus a `WARN` log line and the
counter `vellum_commit_conformance_findings_total`. It names the version because that is what makes it
actionable: the state is in history, so a developer can resolve that version and look, and a later commit that
fixes it does not erase the record that it was once wrong. It names the writer because "this project has 400
violations" is a number and "every one arrived from the writer that declares nothing" is a diagnosis.

**6. A validator that throws is counted separately, not propagated.**
`vellum_commit_conformance_validator_failures_total`. The commit has already happened, so letting the exception
out would turn a detection feature into a write failure — and this is the one failure mode that is otherwise
*invisible*: zero violations and a healthy-looking project. It gets a counter of its own precisely because it
reads the same as success.

**7. A flagged commit does not prove its base.** `lastConformant` is the marker the incremental contract rests on
("the same violations a full validation would return, *given a conformant base*"), so only a clean result sets it.
Marking a non-conformant version conformant would make every later incremental validation on that line unsound,
and silently so.

## 3. What this costs, stated plainly, because the request asked for the tradeoffs

**`OFF` costs a map lookup.** The policy is consulted before anything is resolved, so an ungoverned writer never
materialises a project — which is also what makes the per-writer switch worth having rather than merely tidy. That
is asserted by measuring resolves, not by asserting the validator was not called: declining to govern a writer
costs 0 extra resolves across four commits where governing it costs 5.

**`FLAG` costs exactly what `REJECT` costs.** Both resolve the base, both validate — fully on a base this node has
not proven, incrementally otherwise. Flagging moves the validation after the append and changes nothing about the
bill. There are three triggers for a *full* (materialising) validation and the third is the one that surprises
people:

1. the first governed commit on a project;
2. a base nobody has proven *under the proof that applies now* — which, before slice 4, meant **every project's
   first commit after every restart** and most commits on a second node, because the marker was an in-memory
   `ConcurrentHashMap`. It is now durable and fleet-wide (§7 slice 4), so this trigger fires on a genuinely new
   line of history, a changed metamodel artifact, or a different validator — not on a bounce;
3. any structural change, because incremental validation covers the change's affected closure.

**Taking the cost off the commit thread is a separate decision**, not something `FLAG` implies — and it is now
taken (§7 slice 5). `RepositoryService.withAsyncConformanceAudit` queues the committed version's id and the
examiner re-resolves it, so a flagged commit costs the committing thread what an ungoverned one costs: no
resolve, no apply, no artifact hash, nothing inside the critical section. **It is opt-in**, because the price is
paid by the report rather than by the commit: until the backlog drains, the absence of a finding no longer
distinguishes "examined and clean" from "not examined yet", and no amount of care inside the server removes that.
The figures above are the synchronous ones and remain the cost of the *work*; asynchrony moves it and adds one
resolve, it does not make it smaller.

**What the measurement above does not cover, and slice 2 now does.** When slice 1 landed, the server's
`ConformanceValidatorFactory` defaulted to `NONE` with no implementation, so `conformanceValidator(projectId)`
was always empty for an Ecore project and the policy was never even asked. Slice 2 supplies the factory, and
with it a second cost figure that is the one a deployment actually pays — **the Ecore validator's own cost, not
a Rubric proxy for it**, over the vendored 30,292-element Gutenberg library on the real `library220` metamodel:

| validation | two runs, same machine |
|---|---|
| full | 31.5 and 37.3 ms — about 1 µs per element |
| incremental, attribute edit | 0.001 and 0.002 ms — work proportional to the change, which is the common commit |
| incremental, create or delete | 6.2 and 6.9 ms — the referrer scan, about 0.2 µs per element |

**Two runs, deliberately, and no single figure quoted as the answer.** They differ by ~15%, which is what a
millisecond measurement on one machine is worth; `EcoreConformanceOnARealModelTest` prints them on every build
and asserts the *shape* instead — an attribute edit at least an order of magnitude below a full pass, the scan
within the same order as one. What settles the scoping note's §5/§6 decision rule is the ratio, which is stable
across both runs: a non-promoting referrer scan over a real library costs **roughly a fifth** of a full
validation, so option 1 is the whole answer and the client-side rule and the reverse-reference index stay
unbuilt.

## 4. Options considered

### Granularity

**A — one switch per server.** Rejected: it forces the mixed fleet to answer once for both writers, which is the
problem.

**B — one switch per project.** This is what `withConformance` effectively was. Better, and still wrong for the
case the trigger describes: the untrusted React client and the trusted desktop build write *the same project*.
Per-project cannot express "govern that writer, not this one" at all.

**C — per writer (chosen).** The granularity the case has. It subsumes A and B — `FLAG_EVERY_WRITER`,
`REJECT_EVERY_WRITER` and `UNGOVERNED` are one-liners over the same interface — and costs a lookup.

**D — per operation or per element.** Rejected as a false economy: deciding per operation requires knowing what
the operation means, which is the metamodel knowledge the server does not have, and a policy that must be asked a
thousand times per commit cannot be the cheap guard that makes `OFF` free.

### The default posture

**E — `REJECT` by default** (the "secure default" instinct). Rejected on two counts. It contradicts ADR 0013's
merge-horizon rule at the one seam that *is* the merge boundary. And a refusal there is whole-package: an
offline-first client that queued a session's work learns at push time that none of it is acceptable, which is the
worst available moment to learn it.

**F — `OFF` by default.** Rejected because it makes the feature invisible. A developer who stores a metamodel and
sees nothing cannot tell whether their models conform or whether nothing is looking.

**G — `FLAG` by default (chosen).** Observes without refusing, surfaces a counter and a report, cannot lose work,
and is the posture the merge-horizon rule permits with no further conditions. `REJECT` remains one call away and is
what a server behind writers it does not control should choose *once its writer population is uniform* — which in
practice means the metamodel vintage is pinned, and `METAMODEL_SKEW` (§14.1) is what pins it.

### What identity a policy may key on

This is the security question, and it is why `WriterIdentity` is a record with two named fields instead of an
opaque string:

- **`owner` is authenticated** when the commit arrived through `SecuredRepositoryService`, which passes the
  resolved session's own `username()` and cannot be given another. On the bare `RepositoryService` — an in-process
  embedder, a test — it is whatever the caller passed, and nothing checks it.
- **`declaredMetamodelId` is always self-asserted.** The skew check refuses a declaration that is not the
  project's, so a *lie* is caught whenever the project recorded an id at all; but a writer that declares nothing is
  merely undeclared, and **silence is not an identity**.

So a per-writer policy is a real boundary behind the secured façade and a convention in front of it, and
`ConformancePolicy.flagDeclaredWritersAndRejectTheRest()` — the convenience for the mixed-fleet shape — is
explicitly documented as the wrong choice for a public endpoint, where the posture should key on `owner` or on
nothing at all. Neither field was invented for this: both were already arguments at the commit seam, so per-writer
governance needed **no wire change**.

## 5. The client-side half, which is mostly built and has one real hole

The request asked for client-side construction and validation against the declared metamodel, for rich clients
*and* offline-first web clients. Three families, three different answers today:

| Client family | Construction | Validation |
|---|---|---|
| **EMF (rich, `repository-clientkit-emf`)** | generated model code — most non-conformance is unrepresentable | `EmfValidationConstraint` (`Diagnostician` over a materialised resource) |
| **Rubric / JSON-LD (`repository-clientkit-jsonld`)** | `RubricEditor` rejects a violating edit before it is applied | `RubricValidator`, full and incremental, plus the pre-commit gate |
| **Browser (`vellum-client-web`)** | the TS kit's own editing surface | `ConformanceValidator` — **the server's own rules**, over the schema as data (slice 6) |

**That row read "nothing" until slice 6.** The browser kit could *fetch* the schema — `MetamodelGateway.contentOf`
returns the project's `.ecore` bytes and `catalog()` lists the server-wide ones — and had no validator to hand them
to, because parsing Ecore means EMF and EMF does not transpile. That was the one genuine gap in the client half,
and it was exactly the client the trigger named.

What closed it is **not** a validator written in TypeScript. The rules moved out of `EcoreModelValidator` into one
transpilable class over a data `ConformanceSchema`; the EMF side projects an `.ecore` into that schema; the server
serves the projection on `GET /projects/{id}/conformanceSchema`; and both runtimes run the same class over the
same data. A second implementation was the alternative and the worse one by a distance — two readings of the same
rules diverge, and a client-side validator that disagrees with the server either blocks a legal write (the worse
failure) or passes one the server refuses. §7's slice 6 entry has the two facts that made this sound rather than
hopeful.

**And a schema is not always available**, which is why slice 6 has a second half. A `ConformanceRegistry` entry is
an arbitrary predicate with no data form, so the projection is a *capability* (`ConformanceSchemaSource`) and a
validator that cannot describe itself is reported as undescribable rather than as unconstrained — `schema: null`,
which a client must read as "ask the server", never as "nothing is checked". `POST /projects/{id}/validate` is
that ask: a dry run that resolves, applies and validates, writes nothing, and answers `governed` / `enforced` /
`violations`.

Two things worth stating about the rich-client answer, because they are easy to over-read. `EmfValidationConstraint`
takes a Vellum `Project` and runs `Diagnostician` per root, which **materialises the whole model** — fine for a
scheduled check, wrong for an edit-time guard, and the reason Sonoteca's own EMF validation pass (D-398) transferred
its semantics rather than calling it. And `Diagnostician.VALIDATE_RECURSIVELY` is the lever that makes per-object,
budgeted validation possible at all; anything here that ever wants to validate incrementally on a UI thread wants
it too.

## 6. Consequences

**Good.**

- Server-side enforcement is now optional *and* graduated, at the granularity the mixed-fleet case has, chosen by
  the developer rather than by what a factory happened to be able to build.
- The default no longer contradicts ADR 0013. Before this, the server's only governed behaviour was a refusal at
  the merge boundary that ADR 0013's own rule calls unsafe; that behaviour is still available and is now a
  deliberate choice with its precondition written down.
- A non-conformant write leaves a trace that is not a log line: a bounded report naming the version and the
  writer, a listener seam, and two counters with scrape assertions.
- `OFF` is genuinely free, and that is measured rather than asserted.

- **Slice 2 found a defect that had been latent since ADR 0008 Option B, and the finding is the kind this
  arrangement exists to produce.** `EmfMetamodels` serialized `.ecore` bytes into a resource with a *relative*
  URI, so EMF wrote intra-resource references as `eSuperTypes="metamodel.ecore#//Person"` instead of `#//Person`;
  `fromEcore` read them under a different relative URI, and every supertype, every `EClass`-valued `eType` and
  every `eOpposite` came back an unresolved proxy. A `Writer` loaded from an artifact had no `firstName`. It
  survived because register-on-checkout *skips* an nsURI the client can already resolve — so the round-tripped
  package was never the one in use — and because until this slice nothing on the server read the bytes at all.
  The first thing to interpret a stored artifact reported an undeclared feature for every inherited feature in
  the model. Fixed on both sides (self-contained bytes now; a read-side repair for the artifacts already sitting
  in `metamodel_content` rows), guarded by `EcoreArtifactRoundTripTest`.

- **Slice 5 made a theoretical concurrency hazard a real one, and fixed it.** `InMemoryPersistenceProvider`
  held its per-project scalars — metamodel id, artifact bytes, conformance watermark — in plain
  `LinkedHashMap`s. Nothing had raced them while every conformance read happened inside the per-project commit
  critical section; an examination on an executor reads them while another project's commit thread writes its
  own entries, and a `LinkedHashMap` resized under a concurrent `get` is how a reader ends up in a loop that
  never returns. They are now synchronized, by the same device and for the same stated reason as the project
  registry beside them.

- **Slice 4 found a second staleness bug of the same family as slice 2's.** `uploadMetamodel` wrote new bytes
  and did **not** invalidate `artifactValidators`, which is cached *by metamodel id* — so re-uploading a
  corrected `.ecore` for the same metamodel left the previous validator enforcing for the life of the process,
  with nothing to say so. Found while working out what the watermark's proof had to contain, which is the same
  question one layer up. Fixed, with a test that re-uploads a *stricter* schema and requires the next commit to
  be refused by it.

- **Slice 6 removed a duplicate rather than adding a second implementation, which is the opposite of what a
  client-side validator usually costs.** The rules now exist once (`SchemaModelValidator`), the EMF module keeps
  only the projection, and `EcoreModelValidator` shrank from 540 lines to 165. The browser gained a validator and
  the repository lost a place for two readings of the same rule to drift.

- **Slice 6's mutation run found a nondeterministic encoding** — a JSON document that reshuffled its own arrays
  on every JVM because `Set.copyOf`'s iteration order is salted. It was found through a golden going stale rather
  than through the feature it broke, which is the second time in this ADR that a committed artifact caught
  something no assertion was looking for.

**Costs and hazards.**

- **`FLAG` is not cheap.** It is the same resolve and the same validation as `REJECT`; only the refusal is gone.
  A developer who turns governance on expecting observation to be free will be surprised, which is why
  `ConformancePosture.FLAG`'s own javadoc says so first.
- **Self-declaration.** A policy keyed on `declaredMetamodelId` in front of `SecuredRepositoryService` is telling
  untrusted writers how to reach the lax path. Mitigated by naming which field is which rather than by removing
  the option; the developer's judgement is the point.
- **The report is in memory and per node.** It is a diagnosis aid, not an audit log. An embedder that needs
  durability installs a `Listener`. (So is `lastConformant` — slice 4.)
- **`REJECT` at the merge boundary is still unsafe in a non-uniform fleet.** This ADR does not fix that; it stops
  it being the default and writes down the precondition.
- **A flagged project drifts.** Accept-and-flag means the stored model can be non-conformant and stay that way,
  which is the trade the posture names: detection without refusal. A developer who needs conformance *at rest*
  wants `REJECT`, or a repair pass, and this ADR offers neither as a middle ground.
- **A client-side verdict is not a server-side one, and the gap is named rather than closed.** The browser's
  validator answers "is what I am holding conformant?" — not "would my commit be accepted?", which also depends
  on the posture, on which validator the server runs, and on a head that may have moved. `validate` answers the
  second question, for a base that may have moved by the time the commit arrives. Neither is a guarantee, and a
  client that treats either as one will be surprised on a merge.

- **`schema: null` is the dangerous reply to misread.** A validator with no data form reports as undescribable,
  and a client that reads that as "unconstrained" reports every project clean while the server enforces rules it
  cannot see. The HTTP route, the Java client, the TypeScript gateway and the capability interface each say so in
  prose, because the type cannot.

- **It is a behaviour change for an embedder who already called `withConformance`, and that is the one cost here
  worth calling a migration.** Before this, installing a registry or a factory *meant* reject; now it means flag
  unless a policy says otherwise, so an existing deployment's trust boundary weakens on upgrade with no error and
  no log line at the seam that changed. This is not a theoretical reading: the reactor caught it immediately —
  five assertions across four of ADR 0013's own step-4 integration tests
  (`RubricServerConformanceGateTest`, `RubricServerArtifactProvisioningTest`,
  `RubricServerIncrementalConformanceTest`, `RubricShareAutoUploadTest`) stopped seeing a `ValidationException`.
  They now install `REJECT_EVERY_WRITER` explicitly, which is better than what they had — a test that asserts a
  refusal should name the posture it is asserting rather than inherit it — but the tests are ours and an
  embedder's are not. **An embedder upgrading past this change and wanting the old behaviour must add
  `.withConformancePolicy(ConformancePolicy.REJECT_EVERY_WRITER)`.** There is no way to have both this default and
  no migration; the alternative was keeping `REJECT` the default and contradicting the merge-horizon rule by
  default instead, which is the worse of the two.

## 7. The slices, and which of this depends on which

**Slice 1 — the decision layer. Built.** `ConformancePosture`, `WriterIdentity`, `ConformancePolicy`,
`ConformanceFinding`, `ConformanceReport`, `RepositoryService.withConformancePolicy` / `conformanceReport()`, the
post-append `auditConformance`, and the two counters. Tested by `ConformancePerWriterPostureTest` (14) and
`ConformanceTrustBoundaryTest` (6), including: the default accepts and reports; the finding's version resolves;
two writers get different postures; declining to govern a writer costs no resolve *and* no validation; a flagged
non-conformant commit leaves the base unproven while a clean one proves it; a throwing validator does not take the
commit, is counted apart, and proves nothing; the report is bounded and counts what it dropped; a throwing listener
cannot fail a commit. Three mutations were exercised — one of which showed an assertion that proved nothing and was
rewritten to measure resolves instead. Two consequences the reactor surfaced rather than review: the four Rubric
integration tests above now declare `REJECT_EVERY_WRITER` (see §6), and `withConformancePolicy` is declared in
`CompositionSurfaceTest` as deliberately unkeyed — **with a discharge condition**, because the posture must get a
config key in the same change that first gives a *deployment* a way to turn governance on, and no test can catch
that omission.

**Slice 2 — an Ecore `ConformanceValidatorFactory`. Built.** `EcoreConformance` (the factory) and
`EcoreModelValidator` (the per-element interpreter), in `repository-emf` — the one module that may see both the
server's `ConformanceValidatorFactory` and EMF, since `repository-server` must not acquire an EMF dependency and
`ModuleBoundaryTest` forbids anything under `..clientkit..` from depending on the server tier.

It is the scoping note's **Shape B**: the metamodel is read as *data* and interpreted per element, which is what
keeps it off the OOM path that EMF's own `Diagnostician` is on (`EmfValidationConstraint` maps the whole project
into a `ResourceSet`; that stays where it is, for a sweep). It never calls `Project.element` — existence is
`contains`, every read is `elementForReading` — and `EcoreConformanceOnARealModelTest` asserts that with
`residentElements()`, including for the structural referrer scan, rather than arguing it.

Four things it gets right that are easy to get wrong, each with a test that fails if it is undone:

- **It under-reports rather than over-reports**, in the two places the neutral model is lossy. EMF reports a
  required single-valued feature when `eGet(f, false)` is null, and a primitive never is — so a `lowerBound="1"`
  `EInt` is not a violation to EMF either, and Sonoteca's metamodel has 231 such features. And
  `ModelElement.setAttribute(f, null)` *removes* the key, so "unset" and "set to null" are one state here while
  EMF distinguishes them. A validator whose verdict can refuse a commit must fail open on an ambiguity, not
  closed.
- **It agrees with the mapper about what a value looks like.** An enum travels as its literal name, a custom
  datatype as its EMF factory string, a feature-map member is dropped in favour of its group. Those predicates
  are now *shared* with `EmfModelMapper` rather than re-derived (`EmfEnums`, `EmfFeatureMaps`, `EmfMaps` gained
  the public methods), because a rule in two places is the shape ADR 0018 is about.
- **It skips Vellum's own structure nodes** by the container chain, exactly as `domainOnly` does and for the same
  reason — a domain class called `Model` must stay validated — but without `domainOnly`'s full copy.
- **It never throws.** `RepositoryService` calls the factory inside `commit.validate`, *before* the policy is
  asked, so an exception there fails the write for every writer including one the policy declined. An ambiguous
  type name is a violation, not an `IllegalArgumentException`; unreadable bytes are an empty `Optional` and a
  `WARN`. Because an empty answer is indistinguishable from an ungoverned project, `validatorFor` is the same
  work with the exception left in, so an assembler can fail loudly at startup instead.

`GovernedEcoreCommitTest` closes it end to end — share, upload the `.ecore`, commit something the metamodel
forbids — and shows the per-writer policy doing the thing it exists for: the same change refused for one writer
and accepted for another, on one project with one stored metamodel.

**Slice 3 — the promotion audit. Built.** `RubricValidator` now reads a lazily-resolved project without
materialising it, proven by `residentElements()` in `RubricValidatorLeavesALazyProjectLazyTest` for a full
validation, an incremental one, and the structural referrer scan.

**First, a correction to this entry.** It said "nine places", which came from grepping `.element(` — four of
those nine were `Violation.element(...)`, a static factory that reads no project at all. The real count of
promoting reads was **five**: the whole-project walk, the referrer scan, the affected closure, the
recorded-owner lookup, and the reference target's class. The last is the one worth naming, because it is not a
loop: `checkReference` tested its target with `contains` (free) and then read the target's *class* with
`element(target).type()`, so validating one element promoted its referenced neighbours — on a music library, a
release its tracks, each track its contents. A per-element validator in the local idiom still materialised a
connected component.

**And the audit found a second way a read fails to be one, which this ADR had not anticipated.**
`elementForReading`'s contract is that the caller neither retains *nor mutates* what it is handed, and
`ModelElement`'s per-feature accessors — `references(f)`, `featureMap(f)`, `attributeValues(f)` — are
`computeIfAbsent`. So merely asking *whether* a feature holds anything leaves an empty entry behind under that
name. On a `BlobBackedProject` the decoded element is discarded and the write vanishes; on an
`InMemoryProject`, `elementForReading` is a default delegating to `element`, so it is the project's own element
— a validator asking about every declared feature of every element rewrote the model it was validating. Four
such reads in `RubricValidator`, and **one in production code outside this slice**:
`EmfModelMapper.domainOnly`'s container-chain walk did it to every element of every structured checkout.

**A digest does not see that second defect**, which is why it went unnoticed and is worth recording:
`WireCodec.encodeElement` skips a feature whose collection is empty, on purpose, so an empty entry is not a
change in content. It is a change in *shape* — what every reader asking "which features does this element
have?" from `allReferences().keySet()` sees, and exactly how the same defect produced false
`undeclared-feature` violations in slice 2's Ecore validator. Both guards therefore census feature keys and
keep the digest only as a check that nothing else moved.

**What slice 3 deliberately did not touch.** The scoping note's §3 audit also names the five
`IntegrityConstraint`s, and four of them still read through `element(id)` (five call sites). They are the
*sweep* path rather than the commit path, their current answers are pinned as promoting in
`WhoLeavesALazyProjectLazyTest`, and some of their callers may legitimately want a materialised project — so
converting them is a separate decision with a different cost/benefit, not a continuation of this one.

**Slice 4 — a durable conformance watermark. Built.** `lastConformant` is now a cache in front of a record the
`PersistenceProvider` holds (`projects.conformant_version` / `conformant_proof`, migration V14), so a proven base
survives a restart and is visible to every node. Before this, the incremental path ADR 0013 built was the lucky
case rather than the common one.

**The storage was the easy half. The design content is that a durable claim means less than an in-heap one.**
Held in a field, "version X is conformant" was implicitly qualified by the process that held it: by the artifact
the validator was built from, by the validator that ran, and by that JVM's lifetime. Written to a table it keeps
none of those qualifications and gains a reader — another node, or the same node after an upgrade. So the record
carries a **proof** of what established it, and the incremental path is taken only when the proof the server
would compute *now* matches the one stored:

| part of the proof | the staleness it detects |
|---|---|
| the metamodel id | the project was re-bound to a different schema |
| **a SHA-256 of the stored artifact** | `uploadMetamodel` replaced the `.ecore` — **without changing its id**, because a corrected schema is normally the same metamodel, so nothing else can see this |
| `ModelValidator.provenance()` | a different validator governs it here than there: a registry entry on one node, a factory-built one on another |

A mismatch is not an error; it falls to full validation, which is always correct and re-establishes the invariant
rather than asserting it. The same is true of a provider that stores no watermark at all (every method is a
`default`), an unreadable record, and an unwritable one: **nothing about an optimisation may fail a commit**, and
each of those is a test.

**What the proof cannot detect, named rather than papered over.** A validator whose provenance is unchanged but
whose *behaviour* changed — the ordinary case of upgrading Vellum in place, where a stricter check is exactly
what the release adds — leaves a stored watermark claiming more than the new code would, so violations the new
check would find in that base go unreported until something else forces a full pass. There is no data-driven fix,
so there are two levers: `provenance()` is the validator's own to define and an implementation that changes what
it checks is expected to change what it returns, and `RepositoryService.forgetConformanceWatermark` discards one
project's proof for an operator who has upgraded and wants it re-established from scratch.

**One limitation slice 4 does not remove:** the watermark is one version per project, not per branch, so a commit
based on anything but that version validates fully. The half worth stating is the cost: a clean commit on a
second branch *replaces* the record, so the first branch's proven base is gone and its next commit pays a full
validation too — writers alternating between branches thrash it and each pay in full. That was equally true of
the in-heap map, which was also one entry per project, so slice 4 made the property durable rather than
introducing it; a per-branch watermark is what would fix it. Both halves are a test.

**Slice 5 — validation off the committing thread. Built.** What actually makes `FLAG` cheap, as opposed to
merely non-refusing. `ConformanceAudit` holds a bounded queue per project over an `Executor` the embedder
supplies and owns; the commit path appends, queues four small values (project, branch, version, writer) and
returns. A guard test counts `PersistenceProvider.version` calls *per thread* and requires a flagged commit to
cost the committing thread exactly what an ungoverned one costs.

**The queue holds a version id, never a project.** A queue of resolved projects is the memory shape this
repository has run out of heap over four times, so the examiner re-resolves when it runs — sound because a
finding is *derived*, which is the same property that lets `ConformanceReport` not be durable. The trade is
explicit: the work moves off the commit path and grows by one decode.

**The decision this slice owed: what a report means when it trails the head.** It becomes a **lower bound**. "No
finding for version V" meant "V was examined and was clean"; it now means that *or* "V has not been examined
yet", and nothing in a report can tell them apart. So the audit publishes its progress — `backlog()`,
`examined(projectId)` — and the scrape gains `vellum_commit_conformance_audit_backlog`, exported as `-1` when no
audit is attached so that "flagging runs inline" and "the audit has caught up" are different readings rather
than the same quiet zero. A reader that needs a statement about a branch head compares `examined` with it. This
is the whole reason the slice is opt-in: it is a real loss of meaning, not an implementation detail.

**Back-pressure rather than loss.** A full queue, a refusing executor and a closed audit all send the
examination back to the committing thread — the behaviour this slice replaces — so the degradation is a slower
commit and never an unexamined version. Every fallback is counted, because a node permanently in back-pressure
is a node whose audit is not actually asynchronous.

**One expectation the building falsified.** The reasoning said asynchrony would cost the incremental path: the
incremental contract needs a base some validation has proven, the watermark is only advanced by a validation
that has *finished*, so a burst should queue behind an unproven base and each commit pay a full validation. The
test written for that failed. Because a project's lane is drained **in commit order by one examiner**,
examination *N* runs after *N−1* recorded its watermark, so *N−1* is exactly what proves *N*'s base — the chain
survives the queue, and a clean burst still pays one full validation and the rest incremental. What does cost it
is back-pressure, which examines the newest version while older ones wait: its own base is unproven, and a clean
verdict then advances the watermark past the versions still queued. So one slow examiner costs more than the
commits it could not keep up with, which is the argument for sizing the executor rather than enlarging the
queue. Both halves are tests.

**And one defect of its own, found by a mutation.** `backlog()` first counted only what was waiting, not the
version being examined — so a version polled off the queue and not yet validated was neither reported nor
pending, and a backlog of zero could be reached while the validation that might object was still running. That
is precisely the reading the backlog exists to support, so the number now counts the in-flight examination too.

**What slice 5 does not change.** `REJECT` cannot use this and does not: a refusal that arrives after the
version exists is not a refusal. The audit is per node and in memory, like the report; after a restart its
progress is empty and the durable watermark (slice 4) is the same answer and the place a catch-up would resume
from — catching up is not built.

**Slice 6 — the browser kit's validator, and a dry-run validate. Built.** The gap in §5, closed in the one way
that does not create a second set of rules: the rules moved out of the EMF module.

`SchemaModelValidator` (in `repository-core`, already inside the browser closure) is now **the** conformance
interpreter, over a `ConformanceSchema` — classes, features, bounds, value kinds, enum literals, as data.
`EcoreSchemas` projects an `.ecore` into one, so `EcoreModelValidator` went from 540 lines of interleaved EMF
lookups and rules to 165 lines of projection plus a delegate, with its own 20 tests, the four mapper-agreement
tests and the real-model ITs passing unchanged. `ConformanceSchemaCodec` moves the projection over the wire;
`MergeCoreBundle.validateJson` is the transpiled entry point; `vellum-client-web`'s `ConformanceGateway` /
`ConformanceValidator` are the browser surface.

**Two facts made this sound rather than hopeful, and both were established by reading the code rather than
assumed.** `com/humanfactor/emf/repository/validate/**` was *already* in the J2CL browser closure, so the rules
had somewhere to live that both runtimes compile. And `WireCodec` tags every attribute value with its kind
(`"i"` int, `"l"` long as a decimal string, `"d"` as `doubleToLongBits`) and reconstructs the exact Java type on
decode — which is the single reason an `instanceof` type check answers identically in the JVM and in the browser.
Without that second fact the shared interpreter would have been a shared *source* with two behaviours.

**What is left after that is the compiler, and it has already diverged once.** J2CL's `Double.toString` defers to
JavaScript's algorithm (`1.0` → `1`), which is why the merge parity gates exist. A validator whose messages embed
rendered values is the same shape, so slice 6 ships a sixth parity runner:
`ConformanceParityFixturesTest` generates eight goldens — every scalar kind right, every scalar kind wrong,
numeric boundaries, enum membership, bounds, references including a legal **subtype**, and the two deliberate
under-reports — and `run-parity-conformance.mjs` replays them through the transpiled bundle in the
`transpiled-engine` workflow. The corpus is polarity-checked, because a corpus of only violating cases is
satisfied by a validator that reports everything.

**The dry run (`POST /projects/{id}/validate`) answers three fields rather than a boolean**, because
"is it conformant?" and "would it be accepted?" are different questions: `governed` (is anything checking),
`enforced` (would it be *refused*, i.e. `REJECT`), and the violations. `wouldBeFlagged()` is the reading a client
should treat as its own failure even though the server will not. It writes nothing — no version, no finding, no
watermark, no counter — and a mutation that recorded a watermark from it is killed by name, because a dry run that
proved a base would let a client make the server trust state it never committed.

**It requires WRITE, not READ.** The verdict is about a state the caller composed, it costs a resolve (the
expensive half of a commit) with none of the accounting, and only a writer can act on the answer.

**Six mutations, five killed on the spot.** The survivor was narrowing `declaredFeatureNames` to the features the
rules actually walk — which revealed that the projection's deliberate *width* (transient features and feature-map
members are declared but not checked) had no test, so a value stored under a transient feature's name could have
started being reported as `undeclared-feature` on every commit with the whole suite green. That is now a test.

**And the mutation run found a real defect of its own, in the encoding.** The corpus-freshness check failed with
the only difference being the *order* of a JSON array: `Set.copyOf` returns a set whose iteration order is salted
per JVM, so encoding one in its own order writes a different document on every run. A committed golden goes stale
at random, a schema cannot be cached by its bytes, and two schemas cannot be diffed to see what a metamodel
upload changed. Nothing reads the order back — both ends do set membership — so the codec sorts, and the claim is
a test rather than the absence of a failure.

**And the embedder's side of this is no longer owed.** Every slice report since slice 2 ended with the same two
sentences: Sonoteca's `share` records the metamodel id and not the artifact, so its libraries stay ungoverned
whatever this ADR builds. They now record both, through one place, with a backfill at open for the libraries that
predate it — so an artifact a validator can be reconstructed from exists for the one embedder this work was
scoped against, and a validator built from those stored bytes reports **zero** violations over a 200-track
library. Governance itself stays off there by that product's own decision (the scoping note's §10): what changed
is that turning it on is now wiring a factory and a posture rather than a project.

**And it has been wired, at FLAG, which taught this ADR one thing about slice 5.** Sonoteca installs
`EcoreConformance`, `FLAG_EVERY_WRITER` and `withAsyncConformanceAudit` on the one place it builds its engine;
its own measurement, 200 tracks and three arms alternating in one loop, is that the committing thread allocates
**0.68 MB per commit ungoverned and 0.68 MB flagged off-thread**, against **1.56 MB** when the same validation
runs on that thread, with about 1.3 MB per version moving to the examiner. REJECT stays off there, by §10.

What the embedder had to add is the part this ADR treats as instrumentation: **a reader, and two numbers rather
than one.** Under FLAG the commit succeeds, so a finding reaching no surface changes nothing observable at all —
and because the examination trails the commit, a count of zero findings means "examined and clean" *or* "not
examined yet". `ConformanceAudit.backlog()` is therefore not optional telemetry for a FLAG deployment; it is
half of the verdict, and an embedder that draws the report without it has built a gauge that reads clean before
it has looked. The same measurement also came out of a warning worth repeating here: slice 5's benefit does not
show up in wall clock under a tight commit loop, because the examiner then has no idle time and competes for a
core — per-commit allocation on the committing thread is the figure that separates "the commit does the work"
from "something else is busy".

**What slice 6 does not do.** It does not decide whether a commit will be accepted: that depends on the posture,
on which validator the server actually runs, and on a head that may have moved — `validate` is that question.
It checks only what the projection can express, so whole-state invariants, `EValidator`s and OCL are outside it,
exactly as they are for `EcoreModelValidator` on the server. And the browser's own tests replay the JVM's goldens
through a lookup engine rather than re-deriving them: the claim about the *transpiled* validator belongs to the
parity runner, which needs the opt-in `-Pweb-engine-mergecore` bundle and therefore CI.
