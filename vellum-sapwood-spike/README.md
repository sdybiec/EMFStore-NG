# The Sapwood spike (ADR 0022, phase 1)

A [Sapwood](https://github.com/sdybiec/Sapwood) model's notifications, recorded as Vellum operations and synced
through a testkit workspace on the real engine against an in-memory server set to refuse anything its metamodel
rejects. It answers one question: with a live Ecore model in the browser, do the cases a plain-model app gets wrong
come out right with **no operation written by hand**?

**It is a spike.** It is in no workflow and no sweep, it depends on a Sapwood checkout beside this repository, and its
recorder covers only the shapes the gate needs. What it found is in
[ADR 0022](../docs/adr/0022-sapwood-as-the-browsers-live-model.md), under *As run*, and in the design ledger.

## Running it

```sh
# Sapwood checked out beside this repository, built:
git clone https://github.com/sdybiec/Sapwood ../../sapwood   # i.e. a sibling of EMFStore-NG
(cd ../../sapwood && npm ci && npm run build)

# This repository provisioned as CLAUDE.md says: the engine bundle and the client and testkit dists, fresh.
npm install
npx tsc -p tsconfig.json
npx vitest run
```

Read at Sapwood `d09fb9c`.

## What is here

| File | What it is |
| --- | --- |
| `model/plain.ecore` | The metamodel of `PlainModelClientsNeedTheSchemaTest`, as a file both sides read: items with a containment, a two-way `mentor`/`mentees` pair, and a library with a feature map whose member `held` is unique, plus a derived `count`. |
| `model/ProjectSchema.java` | Projects that file into the conformance schema with Vellum's own Java code (`EcoreSchemas`), so the server judges by the real rules. |
| `model/plain.schema.json` | Its output. |
| `src/model.ts` | A Sapwood resource as Vellum's flat element list: the counterpart of the desktop's `EmfModelMapper`, cut down. |
| `src/recorder.ts` | Sapwood notifications as Vellum operations: the counterpart of the desktop's `NotificationTranslator`, cut down. |
| `test/gate.test.ts` | The gate's four cases, and three controls writing the same edits as an app does today. |

## What it found

| Case | Outcome |
| --- | --- |
| One `eSet` of one end of a two-way reference | **Passes.** Sapwood reports both ends (the far end first, as Java EMF does) and both are recorded. Setting it again to a new partner releases the old partner's end too. The control, one end written by hand, is refused as half a pair. |
| Two users add the same item to a unique feature-map member | **Passes.** The map's notification is recorded with `unique` read from the member's declaration; the merge absorbs the second add. The control, without the mark, has its second sync refused. |
| A write to a derived feature | **Passes, by the recorder's rule.** Sapwood stores an uncomputed derived feature and notifies; the recorder drops any write to a transient feature. The control, written by hand, is refused. |
| Two users each move an item under the other | **Fails.** Each user's move is recorded correctly, as one `reparent`, but the loop is made by the merge, which runs in the engine on the plain model and never asks the Sapwood model anything. Head holds `i1` and `i2` inside each other. |

Three differences from Java EMF met on the way, each worked around here and recorded for Sapwood:

- **Proxies to Ecore's own types do not resolve.** An `.ecore` read by `@sapwood/xmi` keeps `eType` proxies to
  `http://www.eclipse.org/emf/2002/Ecore#//EString` and the like, and `resolveAll` cannot resolve them: a resource
  set finds a proxy's resource only among the resources it holds, never through its package registry by namespace
  URI. `test/support.ts` binds them by hand.
- **A containment REMOVE is delivered before the object has its new container.** On Java EMF the object is already
  in its new container when the old one's REMOVE is delivered (checked here against EMF itself), and the desktop
  translator relies on that to tell a move from a delete. Sapwood's order of notifications matches Java EMF's; the
  model's state while one is delivered does not. The recorder holds the REMOVE until the next notification says which
  it was.
- **A derived feature with no computed body is stored and notifies**, where generated Java EMF code for one has no
  storage and sends nothing. Sapwood's specification says so; a recorder has to filter it.
