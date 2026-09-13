# The browser digest

*What "the transpiled engine must produce the identical digest" actually requires, the hash that is missing, and
the portability hazard that is already there and is the bigger of the two.*

[Detecting model drift](detecting-model-drift.md) §4 states the obligation in one sentence: *the transpiled engine
must produce the identical digest, or the browser tier cannot verify.* Options B and C are built and that sentence
is not satisfied. This note is about what satisfying it means — which turns out to be two problems, only one of
which anybody has been counting.

**Status: both halves are done, and the sentence at the top of this note is now satisfied.** The canonical form
was measured, found broken, and fixed (§3); the gate that was supposed to catch that could not, and now can (§6);
and the hash is written, pinned and running in both runtimes (§5). **The transpiled engine produces the identical
digest** — `state-digest parity: 32/32 fixtures digest to the Java value`.

**Every numbered item in §10's build order is now done, and the last one found a defect on its way out.** The
route-parity gap is closed and the browser verifies itself against the server; cross-examining the browser
torture oracle against the shipped canonicaliser showed it was blind to element `type` and to `maps` — reading a
real divergence as a convergence, in the two tiers whose job is to notice one (§8).

**And canonicalisation is now exercised rather than assumed.** The merge corpus proves the two engines write
the same bytes, so a digest over it agrees for the same reason the bytes do. A second corpus, built the opposite
way round, holds six pairs reached by different insertion orders — four that must digest alike and **two that
must not**, because a canonicaliser that sorted everything would pass the first four and be wrong (§7).

**All thirteen value kinds have since been taken across the boundary, eleven of them for the first time, and
three were broken.** `d` and `l` were wrong; `t` could not run at all — a project containing a date attribute
threw on decode in the browser, and had always done so. `f`, `bd`, `bi`, `b`, `sh`, `by`, `c` and `ref` agree.
All of it is in §3. Two lessons run through it: **a wire form must not depend on a formatter the two runtimes do
not share**, and **the way to find out is to send a value through rather than to read the code** — every one of
the three defects was invisible to inspection and obvious on the first fixture.

---

## 1. The obligation, decomposed

A digest is a canonical form and a hash over it. Both halves have to match, and they fail differently:

| Half | JVM | Browser | Status |
|---|---|---|---|
| Canonical form | `WireCodec.encodeProject` → sorted keys → `Json.write` | the same code, transpiled | **portable — was not, measured and fixed, §3** |
| Hash | `Sha256` — one implementation, transpiled | the same code | **portable — was absent, §5** |

The absent hash was the visible half and the easier one. It was also the half that forced a design change before
anybody wrote a line of it: `ProjectDigest` could not be copied into the browser closure, which is why the digest
had to move out of `Snapshot` and into the versioning engine — `BrowserSourceClosureTest` refused the import the
moment it appeared, because `java.security` is not emulated.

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

> **The test this section implies is not "is the emulation faithful?" but "does anything carry this type's
> output across the boundary?"** `UUID` passes it. Its sibling `emu/Instant` — same package, same reasoning,
> nearly the same sentence in its javadoc — did not, and §3 records what that cost. The argument above is
> correct and was being applied by analogy to a case where its premise was false.

## 3. The canonical form is less portable than the table suggests

Here is the part that was not on anyone's list.

`WireCodec` encodes an attribute with a kind tag so its exact Java type round-trips. There are **thirteen** kinds:
`s b i l d f sh by c bi bd t ref`. The merge-parity corpus — then 19 fixtures, replayed through the transpiled
engine by five Node runners, the thing quoted as establishing byte-for-byte agreement — exercised **two** of them:

```
67 × "k":"s"      (String)
12 × "k":"i"      (Integer)
 0 × everything else
```

No double. No float. No long, boolean, char, BigInteger, BigDecimal, or element-id-as-value. (The corpus is now
**32 fixtures and all thirteen kinds**, because of what follows. **Three of the eleven added were found
broken**, which is the part of this section worth carrying forward. The last two fixtures were added for a
different axis and are worth distinguishing: they widened the corpus by *operation family* rather than by value
kind — it had never held a `MapOperation` — and they carry `ref` in the one position this section's sweep did not
reach, as a map **key**. Five more followed for the `move*` and `composite` families, so the corpus now spans all
eleven operation families as well as all thirteen value kinds. See [the merge-parity gates](the-merge-parity-gates.md) §3.)

That matters here because the canonical form is *JSON text*, and `Json.writeNumber` renders a double with
`StringBuilder.append(double)` — which is `Double.toString`. **`Double.toString` is a JRE emulation in J2CL, and
JavaScript's number-to-string algorithm is not Java's.** They agree on many values and diverge on formatting at
the extremes — exponent notation, the trailing `.0` Java writes and JS does not. Any divergence at all produces
*different canonical text for identical models*, which is a false drift report: the loudest possible failure of a
detector whose whole job is to be believed.

This hazard exists **today**, independently of the digest, and nothing in the tree could see it:

- The parity corpus would catch it, and could not, because no fixture contained a double.
- No Java test can catch it, because it is a transpile-level divergence.
- No vitest suite can catch it, because it needs both engines.

> A byte-for-byte parity claim established over two of thirteen kinds is not wrong. It is **narrower than the
> sentence people quote it as**, and the gap is invisible from either side.

### Measured

The first task was not to write a hash but to add one fixture with a double attribute and run the gate that
already exists. That is `attribute-double-formatting`, and **the divergence is real**:

| attribute | Java golden | transpiled engine |
|---|---|---|
| `whole` | `1.0` | `1` |
| `exponentLarge` | `1.0E21` | `1e+21` |
| `exponentSmall` | `1.0E-7` | `1e-7` |
| `integralExponent` | `1.0E7` | `10000000` |
| `subnormal` | `4.9E-324` | `5e-324` |
| `scale`, `fraction` | `2.5`, `0.1`, `0.30000000000000004` | identical — the controls |

Four of six differ, and the first row is the one that matters: **every whole-number double in every model
serialises differently in the browser.** A `1.0` is not an exotic value, and the divergence is not at the
extremes — it is at the most ordinary value a double can have.

The fixture carries values chosen where the two algorithms are *known* to disagree, plus two controls, and that
was deliberate. One benign double would have passed and been reported as "measured, no divergence" — which is
the shape this repository keeps catching: **a check that cannot fail looks exactly like a check that found
nothing wrong.** The first draft nearly made a subtler version of the same mistake: the incoming operation edited
`whole`, replacing `1.0` with `2.5` in the merged project, so the single most common divergence was carried into
the fixture and then overwritten before the gate saw it.

The hazard is now recorded in the corpus rather than in a paragraph. §6 is about what happened when the gate was
asked to look at it.

### Fixed

The fix is in the *rendering of the value kind*, exactly where §9 said it belonged. `WireCodec` now carries a
double as the **decimal string of `Double.doubleToLongBits`**, and a long as its own decimal string:

```
{"k":"d","v":"4607182418800017408"}    // 1.0
{"k":"d","v":"-9223372036854775808"}   // -0.0
{"k":"d","v":"9218868437227405312"}    // +∞
{"k":"l","v":"9223372036854775807"}    // Long.MAX_VALUE
```

Both ends are integer operations that J2CL emulates exactly, which is the whole point: **the representation had
to stop depending on either runtime's floating-point formatter.** A float widens to double first, exactly as
before, so only the rendering changed. The kind tag still names the Java type, and `decodeValue` accepts either
form, so every blob written before the change still reads — there is no migration to run and no format flag,
because the two forms are distinguishable by JSON type.

**Why a string rather than a JSON number holding the bits.** A JSON number becomes an IEEE-754 double in every
JavaScript consumer, so a 64-bit integer literal is silently rounded — `4607182418800017408` comes back as
`4607182418800017400`. That is not hypothetical for this system: the browser client round-trips its own pending
log through `JSON.parse`/`JSON.stringify` in `workspace-host.ts`, so the bits would have been destroyed by the
client's own crash-recovery path.

> Which turns out to have been a live defect in the `l` kind already. `Long.MAX_VALUE` round-trips through that
> path as `9223372036854776000`. **A long attribute above 2⁵³ was being silently corrupted by the browser's own
> recovery**, and it is fixed in the same change for the same reason — leaving it would have made this note's
> claim that values now survive the boundary exactly false in the one place nobody was looking.

Three kinds now carry their value as a string, and the rule they share is worth stating: **a JSON number is safe
only for values that fit in a double exactly, which means 32-bit integers and nothing else.** `i`, `sh` and `by`
qualify. `l`, `d` and `f` never did — `bi` and `bd` had already been strings for the same reason, so the pattern
was in the codec and had simply not been applied where it was less obvious.

Two things came free. `-0.0` now survives, and so do the infinities and NaN — `Json.writeNumber` refuses a
non-finite number, so a model holding one **could not be serialised at all** before this. That was not a
deliberate restriction anybody wrote down; it was a consequence of the representation.

The pin is on both sides. `WireCodecTest.theExactTextOfADoubleFloatAndLongIsPinned` asserts the exact bytes
against published IEEE-754 patterns — `1.0` is `0x3FF0000000000000` — so *"is this really the bit pattern?"* has
an answer that does not depend on this codebase agreeing with itself. The browser half is §6's text stage, which
replays the fixture through the transpiled engine and compares bytes; it now reports **20/20**.

> A round-trip test would have passed on the old encoding too. **Round-tripping proves the writer and reader
> agree with each other, which is exactly what two disagreeing runtimes each do privately.** Only the text pins
> the thing that crosses.

### Checked next: `bd` and `bi`, which agree

The build order said `bd` was the one to check after the doubles, because `BigDecimal.toString` is **not the
identity on its own input**. Three separate JDK rules decide what it writes: trailing zeros are preserved, a
negative scale stays in scientific form, and the notation switches to scientific once the adjusted exponent
drops below −6. The browser runs J2CL's emulation of all three, and nothing had ever compared them.

`attribute-arbitrary-precision` exercises each rule, plus `BigInteger`:

| value written | JVM writes | rule |
|---|---|---|
| `2.00` | `2.00` | trailing zeros survive |
| `1E+3` | `1E+3` | negative scale stays scientific |
| `0.000001` | `0.000001` | adjusted exponent −6 — stays plain |
| `0.0000001` | `1E-7` | adjusted exponent −7 — becomes scientific |
| `0.00` | `0.00` | a zero still carries its scale |
| `-1.500` | `-1.500` | sign and trailing zeros together |
| `1234…890.123456789` | unchanged | beyond any double, which is why the kind exists |
| `-0` (`bi`) | `0` | `BigInteger` normalises the signed zero |

**They agree — 21/21 on the text stage.** No finding. It is recorded because it ran, and because two of eight
kinds checked this way have now turned out to be broken, so a clean result is information rather than a
formality.

> **The first probe of these values reported two divergences, and was wrong.** It compared the engine's output
> against the *input strings*, so it flagged exactly the two rows above where the JDK itself rewrites the input —
> `0.0000001` → `1E-7` and `-0` → `0`. The oracle was wrong, not the engine. The right oracle is the generator:
> whatever the JVM writes is the golden, and the only question is whether the transpile writes the same thing.
> **A check with a wrong oracle produces findings that look exactly like real ones**, which is the same family as
> a check that cannot fail producing greens that look like real ones.

One half of this is pinned and one is not, and the difference is worth stating precisely. The gate pins the
**round trip**: given a JVM-normalised string, both runtimes re-emit it identically. It does not pin
**normalisation**: what each runtime does with an *un-normalised* string, which is the path a browser-side edit
takes when TypeScript hands `{"k":"bd","v":"1.50"}` straight to the decoder. That half was measured by hand
against the JDK's rules and agrees, and it cannot be expressed as a fixture for a structural reason — a
fixture's `base` is generated by the JVM, so it is always already normalised. **Recorded as measured-but-unpinned
rather than folded into the 21/21**, because a gate's number should mean only what the gate checks.

### Then `f` and `t`: one agrees, one could not run at all

`f` agrees. A float's wire form is the bit pattern of the double it widens to, so only the *decode* was
untested — the `(float)` narrowing, which J2CL implements with `Math.fround`. Checked at the subnormal floor,
`Float.MIN_NORMAL`, `Float.MAX_VALUE`, a decimal not exactly representable in binary32, `-0.0f`, an infinity and
a NaN. All identical.

**`t` was broken, and not subtly.** The first fixture containing a date made the merge core *throw*:

```
Instant.parse: unsupported form in the browser merge core: 1970-01-01T00:00:00Z
```

`java.time` is not emulated by the J2CL JRE, so the merge core substitutes a hand-written `web/emu/Instant`
whose `parse` accepts only its own `epoch:s:n` form. `WireCodec` was writing `Instant.toString()` — ISO-8601 —
and calling `Instant.parse` on the way back. So:

> **A project containing a date attribute could not be decoded in the browser at all.** Not a formatting
> divergence, not a digest concern: checkout of any such model threw. It had been that way for the whole life of
> the browser tier, on the most ordinary value the type has.

The class said so about itself, in the same breath as its justification: *"the merge-algebra parity corpus
carries no `Instant` values, so these methods are linked but not executed by the gate."* Both clauses were true.
The conclusion was not — the codec called `parse` on every `t` it decoded. **The sentence was about the corpus
and was read as though it were about the code.**

The other direction is safe, and that was measured rather than assumed: a browser-authored change package
leaves its log timestamp `null`, so the `epoch:` form never reaches the server. Latent, not live — and the
encoding is now shared with `encodeLog` anyway, since there was no reason to leave two.

The fix is the one already established for doubles: an `Instant` travels as `<epochSecond>:<nano>` — two
integers, no calendar. ISO-8601 prints the fraction in groups of three chosen by the smallest that is exact,
omits it when zero, and signs years outside four digits; none of that is on the wire now, so none of it has to
be emulated. Legacy ISO is still read on the JVM, distinguished by the `T` the new form never contains.

> **The rule has now paid three times: `d`, `l`, and `t` all broke because the wire form depended on a formatter
> the two runtimes do not share.** `bd` and `bi` are the counter-examples that make it a rule rather than a
> tally — both are formatter-dependent too, and both agree, because J2CL's emulation of them is faithful. The
> hazard is not "emulation", it is *unverified* emulation on a value that crosses.

### The last five, and the one that was not cheap

`b`, `sh`, `by`, `c` and `ref` were filed as the cheap ones — *a JSON boolean, two small integers, a
one-character string and an id string, none with a formatter to disagree about.* Four of those five were exactly
that, and checking them was worth the twenty minutes: `sh` and `by` are narrowing casts, `(short)` and `(byte)`
two's-complement truncations that J2CL implements with bit operations rather than the JVM's, so they were
pinned at `MIN_VALUE`, `MAX_VALUE` and `-1` rather than at a spread of ordinary numbers. All agree.

**`c` was not cheap, and the reason is the most reusable thing in this section.** A char is written by
`Json.writeString` — the same hand-written escaper every `s` value goes through — and:

> **The corpus's 67 string values were ten lowercase ASCII words**: `a b incoming local note old orig review
> same urgent`. Not one escape. Not one byte above `0x7f`. In the most-used kind in the corpus, across every
> fixture, for the entire life of the gate.

So `Json.writeString` — seven named escapes, a `\u` path for everything below `0x20` built from
`Integer.toHexString` with hand-rolled zero-padding, and raw pass-through above it — had never been executed on
anything but `[a-z]` by the gate that exists to prove the transpile faithful. `attribute-text-escaping` now
covers all seven escapes, `NUL`, the last control character, `DEL` (which is *not* escaped, being above the
threshold), Latin-1, CJK and an astral code point as a surrogate pair, as both `s` and `c`. **All agree.**

> A kind is cheap when its *representation* is simple. `c` has the simplest representation of the thirteen —
> one character — and the most complicated **encoder**, shared with the kind nobody thought to look at because
> it was already the most exercised. **Exercised often is not the same as exercised widely**, and a count is
> what hides the difference.

One value is deliberately absent. A Java `char` can hold an unpaired surrogate, and that is not a portability
question: `Files.writeString` throws `UnmappableCharacterException`, because the wire form is UTF-8 text and a
lone surrogate has no UTF-8 encoding. It fails loudly on the JVM long before anything reaches a browser, and a
fixture cannot carry it.

The fixture trap from the doubles also repeated itself, which is worth admitting rather than quietly fixing: the
first draft had the incoming operation edit `smallestShort`, so `Short.MIN_VALUE` was carried into the fixture
and overwritten with `32767` before the gate compared anything. Both operations now edit attributes that exist
only to be edited. **The same mistake, in the same shape, three fixtures later.**

And the tree caught the author, which is the happiest way for a section about escaping to end. Writing a fixture
full of control characters put **raw** `0x00`, `0x1f` and `0x7f` bytes into the generator source and into this
repository's own audit ledger — because a `\u0000` written into an editing tool arrives as the character, not
as the six-character escape. `SourceIsTextTest.noTextFileContainsARawControlByte` failed the build and named
both files and both offsets:

> *a raw control byte makes grep, code search, linters and review tools treat the whole file as binary and skip
> it silently.*

The fix is `(char) 0x00` rather than `'\u0000'`, which also avoids a second trap: Java processes `\uXXXX`
escapes **before** tokenising, so the obvious spelling is not a char literal containing NUL but a source file
containing NUL. The goldens were byte-identical afterwards, since the values never changed — only how the
source says them.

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

### Built: A, and the measurement said yes

`Sha256` is 32-bit integer arithmetic and nothing else — SHA-256 is *defined* over 32-bit words, and J2CL
compiles a Java `int` to a JavaScript number with the same wrapping semantics, so the algorithm's natural type is
also the portable one. The 64-bit length field is written as two ints rather than one `long`, because a `long` is
emulated as a pair of ints and there was no reason to pay for it.

It also carries **its own UTF-8 encoder**, and that is the section's own lesson applied to itself:
`String.getBytes(UTF_8)` is a JRE emulation in the browser, and this entire note exists because an unverified
emulation on a value that crosses the boundary is where every defect was. Twelve lines of char arithmetic, pinned
against `getBytes` differentially — including the unpaired surrogate, which has no UTF-8 encoding and which the
JDK replaces with `'?'`. Matching that is a *choice*, so it is pinned rather than left to what the code happens
to do.

**Two independent standards, because neither alone would do:**

| | answers | fails on |
|---|---|---|
| The FIPS 180-4 vectors | *is this really SHA-256?* | a typo in any of the 64 round constants |
| A differential vs `MessageDigest` | *does it agree on inputs nobody wrote down?* | anything the four published inputs miss |

The vectors alone would pass an implementation correct for four inputs. The differential alone would pass two
implementations wrong in the same way — which is not a hypothetical, since **a differential is exactly what
option B above was rejected for.** Flipping one bit of one round constant fails four of the seven tests, in both
directions.

**The cost, measured rather than argued about:** over 256 KiB, `MessageDigest` 0.8 ms against `Sha256` 1.6 ms —
**about 2×**, far inside the budget the note reserved. And the ratio is not what makes it affordable; *where the
digest is taken* is. Snapshots are already materialised by the snapshot policy, and nothing digests on the
per-commit path every node serialises on.

> The note refused to adopt this hash until somebody benchmarked it. That refusal was worth keeping even though
> the answer turned out to be comfortable — **"it was fine" is a measurement result, not a reason the measurement
> was unnecessary.**

## 6. The gate could not see it, and that is the larger finding

The double fixture went in, the gate ran, and it printed `20/20 fixtures agree with the Java goldens ✓`.

That result is false, and the reason is worth more than the divergence it hid. **Every runner compares
`JSON.parse`d values, not text.** `run-parity.mjs`, the worker runner, the session runner, the store runner and
`runner.ts` all parse the engine's output and walk the two structures; the store runner's `jsonEqual` is
`JSON.stringify(a) === JSON.stringify(b)`, which re-renders *both* sides with JavaScript's formatter and so
agrees for the same reason. `1.0E21` and `1e+21` parse to the same JavaScript number.

> **The parity gate has never compared bytes.** It compares values, and JSON parsing normalises away exactly the
> thing that could differ. The strongest claim any runner has ever enforced is *the two engines reach the same
> model* — a real and useful property, and not the one the sentence "byte-for-byte" asserts.

That sentence is quoted in this note, in [the-merge-parity-gates.md](the-merge-parity-gates.md) §5, in the drift
note, and in the module's own header. All of them were wrong in the same direction, and none of them could have
been caught by reading the fixtures — the mistake was in the comparison, which nobody had cause to re-read.

The gate now runs in two stages. Stage one compares values, exactly as before and as the other four runners
still do. Stage two compares the engine's raw output text against the golden's `expected` text, sliced out of
the committed file without parsing it. The divergence is recorded as a named entry in `KNOWN_TEXT_DIVERGENCE`
with its measured reason, and the check **fails in both directions**: a listed fixture that starts agreeing means
the divergence was fixed and the entry is stale, and an unlisted fixture that starts diverging is a new one. A
one-directional version would let the gap widen silently — which is the failure the gap is itself an instance of.
Both directions were injected and observed to fail, along with two more: mislocating the text slice, and deleting
the fixture out from under its own entry.

> A gate that says `20/20 ✓` over a comparison that cannot fail for the reason you care about is worse than no
> gate, because it is quoted. **The corpus was not the weak half; the comparison was.**

The two-directional rule then paid for itself without being asked. Fixing the encoding made the fixture agree,
and the run refused to pass until the now-stale `KNOWN_TEXT_DIVERGENCE` entry was deleted — the same failure the
injected falsification had produced, arriving unprompted in the ordinary course of work. `KNOWN_TEXT_DIVERGENCE`
is empty now, which is not the same as absent: every fixture is still compared as text on every run, and the map
only names the ones allowed to disagree.

## 7. Digest fixtures need the opposite construction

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

### Built: a second corpus, and the half that matters is the negative one

`vellum-client-web/parity/digest/` holds six pairs, each a model reached two ways, and the gate's fourth stage
runs both sides through the transpiled engine.

| pair | rule | digests |
|---|---|---|
| `cross-order-attribute-keys` | 1 — keys sorted recursively | **equal** |
| `cross-order-reference-keys` | 1 | **equal** |
| `cross-order-featuremap-keys` | 1 — the case this note named by hand | **equal** |
| `cross-order-element-order` | 2 — elements are an identity set | **equal** |
| `order-sensitive-multi-attribute` | 3 — indexed order is preserved | **differ** |
| `order-sensitive-multi-reference` | 3 | **differ** |

> **The two negative controls are why this corpus proves anything.** "Digests are equal" is trivially achievable
> by sorting the whole document — which is exactly rule 3's trap, and would make the digest blind to an ordering
> divergence in an *indexed* feature, one of the few things a state digest is uniquely good at catching. **A
> corpus of only positive cases is passed by a canonicaliser that is wrong.**

The two **facet** controls are a separate obligation, and the loader now pins them **by name** rather than by
count. `facet-sensitive-element-type` and `facet-sensitive-map-value` are the only pairs that differ in exactly
one facet, so they are the only reason stage five can catch an oracle blind to a whole facet — which is what it
did. They are also negatives, so the `negative >= 2` floor is satisfied without them by the two order-sensitive
controls, and deleting both leaves the gate at **`6/6 pairs` and exit 0**. Worse, and measured: with them gone,
re-breaking the oracle exactly as it originally was — dropping `type` and `maps` from its facet list — still
reports `torture-oracle cross-examination: 6/6 pairs agree with the digest`. **The defect returns and the gate
built to catch it says everything agrees.**

> A count is satisfied by controls of the wrong kind. What stage five needs is not *two negatives* but *a pair
> that differs in a facet*, and the only assertion shaped like that is one that names them.

That is not a theoretical claim, because it was injected: adding one `out.sort(...)` to `ProjectDigest`'s list
branch — the one-line "fix" the note warns about — fails both controls on the JVM *and* both in the browser,
each naming rule 3. The positive cases keep passing throughout, which is the point: they cannot tell the
difference.

Both halves are asserted per pair, and the precondition is re-checked rather than trusted — the runner fails a
pair whose two sides encode identically, because such a pair agrees for the least interesting reason there is.
The generator refuses to write one too. That refusal has never fired, which is worth saying plainly: it guards a
*silent* failure, not one anyone has hit.

**One real improvement came out of falsifying this.** The four stages overlap — a canonicaliser change moves the
digest, which moves `mergedDigest`, which the text stage sees as a byte difference — so the first stage to throw
was masking the stage that actually named the defect, and a run would report "text divergence" about a
canonicalisation bug. Twice an injection looked like it had not landed for that reason. The runner now evaluates
all four stages and fails once with everything:

```
merge text-parity gate failed for 1 fixture(s):
state-digest parity failed for 1/25 fixtures:
cross-order digest parity failed for 2/6 pairs:
    - two models differing in an INDEXED feature's order digested the same in the browser …
```

## 8. What it unlocked, which was more than the browser

Two things were open. Both are closed, and the second one was hiding a defect.

**`ClientRouteParityTest.KNOWN_GAPS` is closed.** Its entry said the browser could not use this route — *fetching
a server digest it cannot compare against is an answer it cannot use* — and that it was "blocked on the
transpiled-engine parity §4 requires, and closing that closes this." That parity now holds, so the browser
computes its own digest, `RepositoryEndpoint.stateDigest` calls the route, and `WorkspaceHost.verifyAgainstServer`
compares the two. The entry had to go: the list is asserted in **both** directions, so naming a route that is now
reached fails the test.

The result type is three-valued, and keeping it that way is the point. `unverified` — the server holds no digest
for this version, which option B makes the *common* case — is not a variant of `agreed`. **A check that did not
run must not look like a check that found nothing wrong**, and reproducing that inside this feature's own result
type would be the quietest possible way to do it.

> One design decision is worth naming: the browser digests its **base** state, not its working project. The
> working project is base plus uncommitted edits the server has never seen, so digesting *that* would report
> drift on every workspace with pending work — and a detector that cries wolf on the normal case gets switched
> off, after which nothing is looking at all.

**The torture oracle now answers to the shipped canonicaliser — and doing that found a defect in it.**
`e2e/model-oracle.mjs` is what browser-storage and multi-process use to decide *are these replicas the same value?*, and it held its own
copy of the three rules. Stage five of the parity gate now runs it and the digest over the cross-order corpus and
fails when they disagree. The first time it ran, they did:

| pair | digest says | the oracle said |
|---|---|---|
| `facet-sensitive-element-type` | different | **same** |
| `facet-sensitive-map-value` | different | **same** |

The oracle compared id, attributes, references, multiAttributes and featureMaps — **omitting `type` and
`maps`**. So two replicas whose elements had different types, or whose map features held different values, were
reported as equal by the tiers whose entire job is to notice a divergence.

> That is the dangerous direction. A convergence oracle with a false *alarm* wastes an afternoon; one that reads
> a real divergence as a convergence **passes**, and the run is green for the same reason it would have been if
> everything were fine.

Neither omission was deliberate — `maps` had no scenario exercising it, and `type` reads as identity rather than
as content until you ask whether it can change. Both facets are in now, and the cross-examination is what keeps
the list in step with `WireCodec.encodeElement`: a facet the digest covers and the oracle does not fails the gate
by name.

The oracle is still a second implementation, and that is now deliberate rather than unexamined. `ProjectDigest`
is the authority; the oracle exists because **a divergence report has to be readable**, and a digest mismatch
says only that two 64-character strings differ. So the two are held together instead of merged — *two
definitions of "the same model" disagreeing is itself a finding*, which is exactly what it turned out to be.

### What running the tiers afterwards did and did not prove

browser-storage (34/34 at the time) and multi-process (22/22) both passed in real Chromium against a live server with the widened
oracle. That was worth having and was a narrower result than it sounded:

- **It proved the widening did not break them**, which was a real risk rather than a formality. A wider
  comparison can start reporting legitimate differences as divergences, and this one nearly could: had one
  replica carried `maps` as `{}` and another omitted the key, `JSON.stringify` would render the two differently
  and every convergence check would have failed. It does not, because `WireCodec.encodeElement` always emits all
  seven keys — which these runs demonstrate at real-browser scale rather than by inspection.
- **It did not prove the tiers now catch a `type` or `maps` divergence**, because their scenarios produced
  neither. No browser scenario drove the `map` operation family at all, and converged replicas hold the same
  element types, so both added facets were **inert** in those runs. The fix is proven by stage five, in Node,
  against fixtures built to differ.

> Reporting "both tiers green" as evidence the fix works would be the same error the fix was for: **a check that
> cannot fail looks exactly like a check that found nothing wrong**, and a facet nothing exercises is such a
> check.

And asking that question turned up one more overstatement. The oracle exported `ALL_FAMILIES`, documented as
*"the six operation families the engine defines"*. `WireCodec` encodes **eleven** — those six plus `map`,
`moveAttr`, `moveFeatureMap`, `moveRef` and `composite` — so the browser-storage tier's *"the parked log spans all six families, so its
survival means something"* was a breadth claim over 6 of 11, under a constant name that made it sound
exhaustive. Renamed to `DRIVEN_FAMILIES` and the assertions relabelled, because the list is right about what
these scenarios do and the *name* was the part that overstated it. **A constant called `ALL_` is a completeness
claim, and it should be one or be called something else.**

### Then the other five families were driven, and half the inertia went away

The rename left a true statement and an undone job. Both tiers now build their change packages from **all
eleven** families: `map`, `moveAttr`, `moveRef` and `moveFeatureMap` and `composite` joined the six that were
already there, in the browser-storage tier's convergence check (A), its cross-tab recovery check (B) and its branch-isolation check
(D), and in the multi-process tier's per-process edits across two browser processes. **browser-storage 40/40, multi-process 22/22.**

Two construction details are the whole difficulty, and both are the same anti-vacuity problem in different
clothes:

- **Every indexed feature in the scenarios carries two values**, because a move needs something to move. An
  indexed feature with one entry cannot express a reordering at all, so a move operation over it is a no-op
  that still reports as driven — the family would appear in `familiesIn(ops)` and prove nothing. The assertions
  check the **post-move order**, not the presence of the op.
- **Every process and every replica edits a disjoint feature** (`m${i}`, `own${i}`, `c${i}`, …), because two
  actors writing the same indexed feature converge by merge policy rather than by carrying both edits, and an
  assertion that both survived would then be testing the policy instead of the families.

The additions were falsified before being believed: removing the three move operations fails B's ordering
assertion and D's eleven-family spanning check; removing `map` and `composite` fails their two named B
assertions plus D. Both injections restored and re-run green.

What this changes about the paragraph above: **`maps` is no longer inert in either tier.** the multi-process tier's converged heads
carry real map entries from every process, and the browser-storage tier's `convergence`, `cross-tab` and `branch-isolation` checks all
assert on them, so a `maps` divergence
between browser replicas is now something these runs could actually report. **`type` is still inert**, and
structurally so: no operation family changes an element's type, so converged replicas cannot differ in it and no
browser scenario can produce that divergence by editing. That facet's coverage lives in stage five, against a
fixture built to differ, and saying so is more useful than widening a scenario until the sentence sounds
complete.

**The drift detector becomes available to the tier that needs it most.** §3 of the drift note argued the value of
a detector is highest where confidence is lowest — a new binding, a new client tier, a new metamodel family. The
browser *is* the newest tier, running transpiled code over its own stores and sync loop, and it is the one tier
that cannot currently check itself.

## 9. Scope decisions

- **The canonical form's *shape* does not change; the rendering of one value kind did.** Digests are stored on
  versions, so the text matters. §3 found doubles that serialised differently, and the fix went where this bullet
  said it belonged — in the rendering of `d`, `f` and (once measured) `l`, pinned on both sides. The alternative
  was a hand-written portable formatter, which keeps the wire form readable and is a real amount of code to get
  exactly right; `doubleToLongBits` is trivially portable and exact and makes a double opaque. **Opacity was the
  right price**: the wire form is not a human-facing surface, and exactness there is load-bearing for a digest.
  Taken while digests were days old and no deployment had stored one, which is the cheapest this decision was
  ever going to be. Old blobs still decode, so it is a writer change rather than a migration.
- **The JVM stays authoritative.** Where the two disagree and neither is obviously wrong, the JVM's output is the
  definition, because it is what is already written into stored history.
- **No new digest algorithm without a new prefix.** `sha256:` names what produced it; a stored value whose prefix
  lies is worse than one with no prefix at all.
- **The browser verifies; it does not store.** Option B's stored digest is a server concern. The browser needs to
  compute one to compare, and nothing about this asks it to persist one.

## 10. If you are building it

1. ~~**Measure §3 first.**~~ **Done, and it found two things** — the divergence is real (§3, *Measured*) and the
   gate could not see it (§6). Both are recorded in the corpus and in `run-parity.mjs` rather than here. The
   general lesson is the one worth carrying: the measurement that was supposed to take two seconds took two
   seconds, and then the *result* took an hour, because a green gate had to be disbelieved before it could be
   read.
2. ~~**Decide the rendering of `d` and `f`.**~~ **Done** — bit patterns as decimal strings, §3 *Fixed*, pinned on
   both sides, and it took `l` with it. The canonical form is portable; **the hash is now the only thing between
   here and a browser that can verify.**
3. ~~**Then widen the corpus by kind, not by count.**~~ **Done — all thirteen kinds cross now**, and three of
   the eleven newly checked were broken (§3). The prediction that the last five were "cheap" was right about
   four of them and wrong about `c`, which shares `Json.writeString` with the most-used kind in the corpus and
   found that 67 string values had been ten lowercase ASCII words. If you add a kind, add the values its
   *encoder* branches on, not a value of its type.
4. ~~**Write the hash once and pin it to published vectors.**~~ **Done** (§5). `Sha256`, int-only, its own UTF-8
   encoder, pinned to FIPS 180-4 *and* cross-examined against `MessageDigest`. `ProjectDigest` joined the browser
   closure with it, `MergeCoreBundle.digestJson` exposes it, and the gate gained a third stage:
   **`state-digest parity: 32/32 fixtures digest to the Java value`.** Cost measured at ~2×, which is inside
   budget and is not the reason it is affordable — *where* the digest is taken is.
5. ~~**Build the cross-order fixtures deliberately.**~~ **Done** (§7) — six pairs in their own corpus, both
   halves asserted, and **two negative controls** without which the set would be passed by a canonicaliser that
   sorts the whole document. Injecting exactly that one-line "fix" fails both controls on both sides.
6. **Do not make the digest asynchronous** to reach `crypto.subtle`. The convenience is real and the cost is a
   second API shape for a single definition.
7. ~~**Close the two open entries.**~~ **Done** (§8). The route-parity gap is gone and the browser verifies
   against the server; the torture oracle is cross-examined against the shipped canonicaliser, **which found it
   blind to two whole facets** — element `type` and `maps` — in the dangerous direction. Closing a debt is worth
   doing for the debt; this one was also worth doing for what it turned up on the way.
