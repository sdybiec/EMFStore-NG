# The browser digest

*What "the transpiled engine must produce the identical digest" actually requires, the hash that is missing, and
the portability hazard that is already there and is the bigger of the two.*

[Detecting model drift](detecting-model-drift.md) §4 states the obligation in one sentence: *the transpiled engine
must produce the identical digest, or the browser tier cannot verify.* Options B and C are built and that sentence
is not satisfied. This note is about what satisfying it means — which turns out to be two problems, only one of
which anybody has been counting.

---

## 1. The obligation, decomposed

A digest is a canonical form and a hash over it. Both halves have to match, and they fail differently:

| Half | JVM | Browser | Status |
|---|---|---|---|
| Canonical form | `WireCodec.encodeProject` → sorted keys → `Json.write` | the same code, transpiled | **believed portable — §3 says why that belief is thinner than it looks** |
| Hash | `MessageDigest.getInstance("SHA-256")` | nothing | **absent** |

The absent hash is the visible half and the easier one. It is also the half that has already forced a design
change: `ProjectDigest` cannot be copied into the browser closure, which is why the digest had to move out of
`Snapshot` and into the versioning engine — `BrowserSourceClosureTest` refused the import the moment it appeared.

> That refusal is worth keeping in view. **The parity obligation was recorded as future work and was already a
> constraint on where the code could live.** It arrived as a build failure rather than as a paragraph, and it will
> do so again for anything else that wants to hash.

## 2. The browser already has a hash that disagrees, and that is exactly why it is safe

`web/emu/UUID.nameUUIDFromBytes` exists because the J2CL JRE does not emulate `java.util.UUID`. Its body is:

```java
int h = 0;
for (byte b : name) {
    h = h * 31 + b;
}
```

That is not MD5. It is not close to MD5. Two engines handed the same bytes produce different ids, and the class
says so plainly — *"a simple digest; unused by the parity gate"*. The same tolerance is recorded on the JVM side:
`ModelElementId` carries `@GwtIncompatible // UUID.nameUUIDFromBytes (MD5) — not exercised in the browser`.

Both are correct. A hash nobody compares across the boundary can differ harmlessly, and pretending otherwise
would have cost an MD5 implementation for no benefit.

> **A state digest is the one hash that cannot borrow that tolerance, because being compared across the boundary
> is its entire definition.** Everything a hash is allowed to be sloppy about here, it is allowed to be sloppy
> about precisely because nothing compares it — and the digest is the thing that compares.

So the emu package is a precedent for *where* a browser-side hash goes and an anti-precedent for *how faithful*
it has to be.

## 3. The canonical form is less portable than the table suggests

Here is the part that was not on anyone's list.

`WireCodec` encodes an attribute with a kind tag so its exact Java type round-trips. There are **thirteen** kinds:
`s b i l d f sh by c bi bd t ref`. The merge-parity corpus — 19 fixtures, replayed through the transpiled engine
by five Node runners, the thing that establishes byte-for-byte agreement — exercises **two** of them:

```
67 × "k":"s"      (String)
12 × "k":"i"      (Integer)
 0 × everything else
```

No double. No float. No long, boolean, char, BigInteger, BigDecimal, or element-id-as-value.

That matters here because the canonical form is *JSON text*, and `Json.writeNumber` renders a double with
`StringBuilder.append(double)` — which is `Double.toString`. **`Double.toString` is a JRE emulation in J2CL, and
JavaScript's number-to-string algorithm is not Java's.** They agree on many values and diverge on formatting at
the extremes — exponent notation, the trailing `.0` Java writes and JS does not. Any divergence at all produces
*different canonical text for identical models*, which is a false drift report: the loudest possible failure of a
detector whose whole job is to be believed.

This hazard exists **today**, independently of the digest, and nothing in the tree can see it:

- The parity corpus would catch it, and cannot, because no fixture contains a double.
- No Java test can catch it, because it is a transpile-level divergence.
- No vitest suite can catch it, because it needs both engines.

> A byte-for-byte parity claim established over two of thirteen kinds is not wrong. It is **narrower than the
> sentence people quote it as**, and the gap is invisible from either side.

The first task of this work is therefore not to write a hash. It is to add one fixture with a double attribute
and run the gate that already exists — five runners, two seconds — and find out.

## 4. `crypto.subtle` is the attractive wrong answer

The browser has SHA-256 natively, audited and fast, in `crypto.subtle.digest`. It is the obvious answer and it
does not fit, for a reason that has nothing to do with cryptography:

**It is asynchronous.** `crypto.subtle.digest` returns a Promise.

`ProjectDigest.of(Project)` is synchronous and is called from the versioning engine while capturing a snapshot,
from a client verifying after an update, and from the convergence oracle inside an assertion. Making it async
propagates outward through every one of those, and on the JVM the asynchrony buys nothing — `MessageDigest` is a
synchronous call over bytes already in memory.

So the end state would be a synchronous digest API on the JVM and an asynchronous one in the browser: **two
shapes for the one definition that exists to be single**. That is the failure this whole feature was built to
detect, reproduced inside its own solution — the same shape as option D in the drift note, where a history digest
looks like a state digest and is not.

There is a narrower version that does fit: use `crypto.subtle` only where the call site is *already* async — the
browser's own sync loop, which crosses a Web Worker RPC boundary anyway. That is worth knowing, and it is not a
substitute for a synchronous digest, because the oracle and the snapshot path are not async and should not
become so.

## 5. Three ways to have one hash

### A — a pure-Java SHA-256, transpiled, used by both

Both runtimes call the same code. Identity is by construction rather than by agreement, which is the property
that matters: there is no second implementation to drift.

- **Synchronous**, so no call site changes.
- **Pinnable hard.** SHA-256 has published test vectors; "is this really SHA-256?" becomes decidable rather than
  trusted, which is not true of most things one hand-writes.
- Costs: a hash primitive in the tree, and the JVM gives up `MessageDigest`'s intrinsic. That cost is bounded by
  where option B already digests — at snapshots, not on the commit path — but **it is a cost to measure before
  committing, not to argue about.** That is the same discipline the drift note applied when it refused option A
  until somebody benchmarked it.

### B — two implementations, proven to agree

`MessageDigest` on the JVM, transpiled SHA-256 in the browser, and a test that they produce the same bytes.

Faster, and it reintroduces the thing being eliminated. The proof is a test, tests go vacuous, and *this
particular* test goes vacuous in the way this repository keeps finding: it would run over whatever inputs
somebody thought of, which — see §3 — has historically been strings and integers.

### C — a non-cryptographic digest both can compute trivially

A 128-bit FNV or xxHash is a few lines, synchronous, and identical in both runtimes with no emulation question at
all.

It is cheaper than it looks and it changes what the stored value means. `sha256:` is a prefix on every digest
already written to a version; a different algorithm is a different prefix and a format migration. More
importantly, a value that looks like a checksum and is returned to clients will eventually be read as an
integrity guarantee by somebody, and a non-cryptographic hash is not one. **The prefix is a promise, and the
cheapest option is the one that quietly changes what was promised.**

### Which

**A**, unless the measurement in its own bullet says otherwise. One implementation is the entire point of the
exercise; B is the version of A that keeps the bug, and C buys its cheapness by weakening a claim that is already
in the stored format.

## 6. The corpus cannot test this, and the reason is structural

The obvious plan is to add an `expectedDigest` to each of the 19 fixtures and assert it in the five runners. It
would pass immediately, and it would be worthless.

The fixtures are compared **byte for byte**. That works only where both engines produce the same serialisation,
including the same feature-key insertion order — and every fixture is constructed so they do. A digest computed
over such a fixture agrees for the same reason the bytes agree, and **never exercises canonicalisation at all**.
The check would pass on day one and keep passing if the browser's canonicaliser sorted nothing.

The two gates want opposite fixtures:

| Gate | Needs fixtures where the two sides… |
|---|---|
| byte-for-byte parity | **agree** on serialisation |
| digest parity | **disagree** on serialisation and agree on value |

So digest parity needs new fixtures built the other way round: the same model reached by two insertion orders,
asserting **both** that the digests are equal *and* that the raw bytes are not. Without the second half it is the
same vacuity one layer up — a test that cannot tell canonicalisation from coincidence.

That is also the fixture class the drift note said the corpus does not exercise, arriving as a concrete
requirement: *cross-order feature insertion*.

## 7. What it unlocks, which is more than the browser

Two things close that are currently open, and one gets stronger.

**`ClientRouteParityTest.KNOWN_GAPS` closes.** The browser client is recorded there as unable to reach
`stateDigest`, because fetching a server digest it cannot compare against is an answer it cannot use. With a
browser digest the route is wired and the debt is paid.

**Tier WA's oracle joins the definition.** The browser torture tier already runs the deep oracles — serial
replay, reverse-cancellation, INV-1, the merge-algebra axiom, detector self-agreement — on the transpiled engine,
and answers "are these the same model?" with `model-oracle.mjs`. That file holds the same three rules and is
still a second implementation of them. With a transpiled digest it can assert through the shipped canonicaliser,
exactly as the JVM oracle now does, and **"one canonicaliser" becomes literally true instead of nearly true.**

**The drift detector becomes available to the tier that needs it most.** §3 of the drift note argued the value of
a detector is highest where confidence is lowest — a new binding, a new client tier, a new metamodel family. The
browser *is* the newest tier, running transpiled code over its own stores and sync loop, and it is the one tier
that cannot currently check itself.

## 8. Scope decisions

- **The canonical form does not change.** Whatever the browser does, it must produce the text `ProjectDigest`
  already produces, because digests are stored on versions. If §3's investigation finds a double that serialises
  differently, the fix is in the *rendering of that value kind* — pinned on both sides — not in the canonical
  form's shape.
- **The JVM stays authoritative.** Where the two disagree and neither is obviously wrong, the JVM's output is the
  definition, because it is what is already written into stored history.
- **No new digest algorithm without a new prefix.** `sha256:` names what produced it; a stored value whose prefix
  lies is worse than one with no prefix at all.
- **The browser verifies; it does not store.** Option B's stored digest is a server concern. The browser needs to
  compute one to compare, and nothing about this asks it to persist one.

## 9. If you are building it

1. **Measure §3 first.** One fixture with a double attribute, through the five existing runners. Two seconds, and
   it decides whether this is one problem or two.
2. **Then widen the corpus by kind, not by count.** Eleven of thirteen value kinds have never crossed the
   transpile boundary in a test. That is a parity claim waiting to be narrower than it sounds.
3. **Write the hash once and pin it to published vectors**, so its correctness is decidable rather than asserted.
4. **Build the cross-order fixtures deliberately**, and assert both halves — digests equal, bytes unequal. One
   without the other is a check that cannot fail for its own reason.
5. **Do not make the digest asynchronous** to reach `crypto.subtle`. The convenience is real and the cost is a
   second API shape for a single definition.
6. **Close the two open entries when it lands** — the route-parity gap and the browser oracle — rather than
   leaving the obligation half-paid in a way nobody can see.
