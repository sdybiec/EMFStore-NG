# Configuration

*For anyone adding a setting to Vellum, and for anyone who has been handed a key and told it does something.*

[The config reference](../config-reference.md) lists the keys. This is about the machinery around them — and
about the two ways a setting can exist without working, both of which this repository has shipped and then
caught.

---

## 1. The reference is generated, so it cannot drift by omission

The key table in the reference is not hand-maintained. A schema declares the keys, and rendering it produces the
table the document carries verbatim; the surrounding prose is hand-written around that block.

A test asserts that the committed document **contains the currently generated block**, so a key added to the
schema and never documented fails the build. That is not a hypothetical requirement — it is exactly what
happened when several browser and presence keys were added to the schema and the reference was never
regenerated.

Two details in that check are worth carrying:

**Containment, not equality.** The document is generated block plus hand-written prose, so whole-file equality
would forbid the prose. Asserting containment pins the thing that must not drift and leaves the rest editable.

**Line endings are normalised first, and the reason is the claim.** What must not drift is the table's
*content*, and a newline convention is not content. The generator emits `\n`; on a checkout that rewrote the
document to CRLF — which Git for Windows does by default — a raw comparison fails at the first line break and
reports drift that has not happened. The repository pins LF in `.gitattributes`, which is the real fix; the
normalisation keeps the assertion about the thing it is about even on a working copy made some other way.

## 2. Three sources, one precedence, typed and fail-fast

Environment variables, then a properties file, then built-in defaults — first hit wins. A key `vellum.db.url` is
read from `VELLUM_DB_URL`, uppercased with separators folded to underscores.

Accessors are typed and reject malformed values **naming the offending key**, which is the difference between a
misconfiguration an operator can fix and a stack trace they have to bisect.

Boot validation reports **every** missing or invalid key at once, rather than failing on the first:

> A deployment that surfaces one error per restart teaches its operator to fix one thing and try again. Reporting
> the full error set on the first boot is how a misconfiguration becomes a single edit instead of a loop.

## 3. Secrets are deliberately not configuration

Keys marked secret are resolved through a separate provider, not through any config source, so credentials stay
out of files and images. The default binding reads injected environment; a vault or KMS binding implements the
same one-method seam.

Two properties follow from treating them as a different kind of thing rather than a flagged config key: they are
returned as a wipeable `char[]` rather than a `String`, and they are never logged. A secret that is *a config key
with a flag* eventually gets printed by something that iterates config keys.

## 4. Boot-only against mutable, and why the split is visible

Boot loads and validates the layered config once. A runtime overlay then holds overrides for the keys declared
**mutable**, and the owning subsystem re-reads its setting on each change.

This is the incident-response path — raise a rate limit under abuse, drop an admission cap under memory
pressure, revert afterwards — and it is deliberately narrow:

| | |
|---|---|
| Setting one | Operator-gated, validated the same way boot is, applied live, and written to the **audit log** |
| Rejected | An unknown key, a **boot-only** key, or a malformed value |
| Readable | Each mutable key's effective value, its default, and whether it is currently overridden |
| Reversible | A reset clears the override and reverts to the boot value |

The "whether it is currently overridden" column is the one that matters at three in the morning. A live value
that differs from the documented default, with no indication that someone changed it, is how an incident
acquires a second mystery.

## 5. A setting is a knob only if it reaches something

Here is the first way a setting can exist and not work.

Six settings on shipped components — a node drain timeout, an event-stream follower budget, a re-authorization
interval for live streams and presence sockets, a campaign lease and retry budget, and read-repair — had a
builder method and **no config key**. They were reachable only by an embedder who constructed the component
themselves.

> For anyone deploying the server, they were **constants wearing the shape of settings.**

They were at least declared as untuned, with reasons, in a composition guard — so they were visible as a known
gap rather than merely absent. Closing it produced a rule worth more than the six keys:

**Every test observes the setting's *effect*, never that the launcher called a builder.**

That distinction is not pedantic, and the drain is why. It lives on *two* classes. The one a reader of the
launcher sees does nothing at all under the default provider — the HTTP server there is handler-only and the
socket belongs to Jetty. Wiring only that one would have produced **a knob that reads as configured and severs
every request anyway**: the setting present, the documentation honest-looking, the behaviour unchanged.

A test that asserted "the launcher called `withGracefulStopSeconds`" would have passed.

## 6. The guard that guarded nothing

Here is the second way, and it is the one this repository keeps rediscovering in new places.

The reference-drift check above located the document by a fixed relative path, correct only while its module sat
exactly one level below the repository root. Any other layout made the document "not reachable" — and the check
**skipped** rather than failed, on the reasonable-sounding grounds that an unusual build layout should not break
the build.

> So a missing, moved or renamed document turned the drift pin off silently and left a green build behind it.

The fix was two changes, and only one of them is the interesting one. Walking up to the repository root removes
the fragility the skip was compensating for. *Then* the check can fail honestly when the document is genuinely
gone — which is the point, because **a pin that cannot find what it pins is not a passing pin.**

The failure message now says where it looked, and why it no longer skips.

## 7. Adding a setting

1. **Declare it in the schema**, with its type, default and whether it is a secret. The reference regenerates
   from that; nothing else needs editing.
2. **Decide boot-only or mutable**, and mean it. Mutable is the incident path, not a convenience — every mutable
   key is a thing an operator can change under pressure and a thing the audit log must record.
3. **Wire it to the thing it tunes, and test the effect.** Not that a builder was called. If the setting lives
   on two classes, find out which one the deployed provider actually uses.
4. **If you cannot wire it yet, declare it untuned with a reason.** A visible gap is worth far more than a key
   that does nothing, and this is how the six above were eventually found.
5. **Secrets go through the secrets provider**, never a config source.
