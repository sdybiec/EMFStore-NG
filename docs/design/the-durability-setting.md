# The durability setting

*One boolean out of seventy-eight, why it behaves unlike the rest of them, and the question its default is
quietly answering.*

`vellum.db.force-writes` turns on the mechanism in [the forcing filesystem](the-forcing-filesystem.md), through
the seam in [the storage-durability SPI](the-storage-durability-spi.md). This note is about the *setting* — the
part an operator actually touches, and the only part most of them will ever see.

---

## 1. A durability key is unlike the other seventy-seven

Vellum's config surface is 78 keys. Almost all of them change something an operator can observe: a port opens, a
budget binds, a cache holds more, a campaign runs faster. Get one wrong and the system tells you, usually
immediately and usually loudly.

This one is different in a way that decides everything else about its design:

> **It changes a guarantee rather than a behaviour.** A node with it off and a node with it on are
> indistinguishable — same throughput to within a few milliseconds a commit, same API, same logs, same metrics,
> same test results — until a machine loses power, which may be never.

So the ordinary config affordances do not help here. There is no "try it and see", no canary that reveals the
difference, and no failing request to investigate. Everything below follows from having to make an invisible
setting legible by other means.

## 2. One boolean, three outcomes

The key is a boolean because the operator's intent is binary: *I want acknowledged commits to survive a power
cut.* What is not binary is the engine's situation, so the setting resolves three ways:

| Situation | Outcome |
|---|---|
| A provider can force writes (file-backed H2) | Forced — the URL is routed through the forcing filesystem |
| The engine is already durable (PostgreSQL) | **No-op, with a reason** — nothing added, nothing refused |
| Nothing can assure this datastore | **Refuses to start** |

Keeping the *key* binary while the *answer* has three cases is deliberate. An operator asking for durability
should not have to know which engine needs what — that is the system's job, and encoding it in the key
(`force-writes=filesystem|engine|none`) would make every deployment restate a fact the code already knows.

The third row is the unusual one. Of 78 keys, three refuse to boot when they cannot be honoured, and this is
one. The reasoning is [the SPI note](the-storage-durability-spi.md) §4: falling back would hand the operator the
exact configuration they configured *against*, and the first evidence would be a power cut.

## 3. Why it is not hot-reloadable

Seven of the 78 keys are mutable at runtime. This is not one, and should not become one.

The forcing filesystem is selected by a scheme in the JDBC URL, which is read once when the datasource is built.
Flipping the setting live would mean rebuilding the datasource and reopening the store underneath a running
node — and the honest version of that is a restart.

The temptation is to mark it mutable anyway and quietly apply it to *new* connections. That would be worse than
not supporting it: an operator who set it at 3 a.m. during an incident would see the key change, see no error,
and still be running a store opened without it.

> **A setting that reports itself changed and is not is the only thing worse than one that cannot change.**

## 4. The cost lives in the key's own description

The schema entry says what it costs, in the schema, not only in a note:

> *fsync every store write so a power cut cannot lose an acknowledged commit. H2 does not fsync on commit at any
> WRITE_DELAY, so a file-backed node is process-crash durable and not power-loss durable without this. Costs
> ~3.2 fsyncs per commit; needs a StorageDurability provider on the classpath (repository-h2 for H2) and refuses
> to start without one.*

That is long for a key description and it is the right length. The description is rendered into
[the config reference](../config-reference.md), which is where somebody decides — and a decision about trading
commit latency for a durability guarantee cannot be made from the word `false`. **Putting the price anywhere
else means the person paying it reads the price after choosing.**

## 5. The default is the undurable one, and that is a choice

`false`. It is worth being honest that this is arguable rather than obvious.

**For `false`.** Turning it on costs about 3 ms of commit latency on a device where an fsync is ~1 ms, and
flipping a default silently re-prices every existing file-backed deployment. A new capability that changes
performance should be opted into.

**For `true`, which is the stronger case.** The safe default for a durability setting is the durable one. And
there is an internal inconsistency that settles it on the merits: **the client already fsyncs its pending log
per record** — `DurablePendingLog`'s sync-each policy, at the same ~1 ms — so a default-`false` server discards,
on power loss, exactly the durability the client has been paying for. The two halves of the same product
disagree about whether an acknowledged edit should survive a power cut.

> A system whose client pays for a guarantee its server then drops is not making a performance trade-off. It is
> making the trade-off twice, in opposite directions, and getting the cost of one with the benefit of neither.

The position this note takes: `false` is defensible as a *migration* stance and not as a destination. What it
should not be is unexamined — which is what a default becomes the moment nobody writes down why it is what it
is.

## 6. Nothing announces which posture you are in

This is the gap, and it is the one worth fixing next.

A node's startup banner reports its **security** posture in plain language, per port, on every boot:

```
Vellum node up — repository :8080 [TLS], admin :8081 [plaintext] …
```

It says nothing about its **durability** posture. So an operator has to already know the setting exists to
discover they do not have it, and the two facts are the same kind of thing — an invisible guarantee whose state
somebody needs to be able to check without reading the source.

> `[plaintext]` is on the banner because shipping unencrypted by accident is a thing that happens to people.
> Shipping non-durable by accident is also a thing that happens to people, and it is quieter.

The fix is small — the banner already computes and prints several conditional postures — and it is not
implemented. Recorded here rather than done, because it is a change to what every deployment prints on boot and
belongs in a turn of its own.

## 7. Enabled is not engaged

Even with the key set and a provider present, "configured" and "working" are different claims. The H2 provider
counts forced writes for exactly this reason: a filesystem that registered and is never reached looks identical,
from the config, to one doing its job.

That counter is the only way to answer *is it actually happening?* without cutting power to a machine. It is the
same discipline as §1 — an invisible property needs a deliberate window, because the default state of an
invisible property is "assumed".

## 8. If you are setting it

1. **Set it on any file-backed deployment you would be unhappy to lose commits from.** The cost is latency, not
   throughput, and it is a few milliseconds.
2. **Keep `;WRITE_DELAY=0` as well.** The two are orthogonal — one governs when H2 hands bytes to the
   filesystem, the other what happens to them next — and there is a guard on the first because documentation
   drifted off it once.
3. **Expect a restart**, not a reload.
4. **Setting it on PostgreSQL is harmless and honest.** It resolves to a no-op with a stated reason rather than
   a refusal, which is what makes one configuration shareable between a development box and production.
5. **Check the forced-write counter**, not the config, when you want to know it is working.
6. **Do not read its absence as safety.** Nothing on this node will tell you it is not power-loss durable, which
   is §6 and the reason that gap is worth closing.
