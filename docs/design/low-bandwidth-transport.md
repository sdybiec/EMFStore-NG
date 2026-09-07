# Vellum on a low-bandwidth, high-latency link

Measured, not argued. Every number here came from a probe against the real `WireCodec`/`Json` encoders and the
real transports; where a claim could not be measured it says so.

## 1. Three costs, and Vellum had already paid two

A bad link charges three separable things, and it is worth keeping them apart because the fixes are unrelated.

**Round trips.** Already pinned, as protocol invariants rather than as advice.
[`HighLatencyTransportBenchmarkTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/client/HighLatencyTransportBenchmarkTest.java)
asserts them: an offline edit costs **0**, a commit **1**, an update **1**, a locked
sync **4** (`acquireLock` + `update` + `commit` + `releaseLock`). Editing is free regardless of
the link — the offline-first payoff — and sync-back wall-clock is round-trips × RTT + compute.

**Connection setup.** Already handled. `RepositoryHttpClient.https(...)` builds a client preferring **HTTP/2 via
ALPN** with transparent HTTP/1.1 fallback, so a session reuses one connection and gets HPACK header compression.
`JavaNetHessianConnectionFactory` routes Hessian RPC over *that same* `HttpClient`, so both ports share one
connection pool and one TLS session rather than each opening their own.

**Bytes.** Was untouched. There was no compression anywhere — no `GzipHandler`, nothing setting `Accept-Encoding`
or `Content-Encoding`. That is what this note is about.

## 2. What the payloads actually weigh

Built through the production encoders; JSON via `WireCodec` + `Json`, binary via Hessian 2.

| payload | JSON | JSON + gzip | Hessian | Hessian + gzip | Hessian ÷ JSON |
|---|--:|--:|--:|--:|--:|
| 2 ops | 391 | 247 (63%) | 472 | 281 | **1.21** |
| 20 ops | 3,028 | 349 (12%) | 1,041 | 376 | 0.34 |
| 200 ops | 29,668 | **1,177 (4%)** | 6,982 | 1,081 | 0.24 |
| 2,000 ops | 298,768 | 9,799 (3%) | 68,773 | 8,828 | 0.23 |
| project, 500 elements | 80,294 | **2,893 (4%)** | — | — | — |

Three things fall out, and the first is the one that decided the work:

- **Compression dominates format choice.** At 200 operations, gzipped JSON (1,177) is six times smaller than
  *uncompressed Hessian* (6,982) and within 9% of gzipped Hessian (1,081). JSON compresses to 3–4% precisely
  because it is repetitive, which is also why it is large; Hessian only reaches 13–15% because it is already
  dense. Adding gzip to the JSON port captures almost all of the available saving; switching transport on top of
  that buys single-digit percent.
- **At small sizes binary is *worse*.** A two-operation package is 1.21× larger in Hessian than in JSON, because
  type metadata costs more than the braces it replaces. For the chattiest calls the win is round trips and
  connection reuse, never bytes.
- **A checkout is the biggest single transfer**, and 80 KB → 2.9 KB is the largest absolute saving on the port.

*Caveat, stated because the probe needed it:* serializing an operation list directly through `Hessian2Output`
required `--add-opens java.base/java.util=ALL-UNNAMED`. That is an artifact of driving the serializer by hand —
the production path goes through `HessianProxyFactory`, and `HessianPortCountersTest` transmits a real
`CreateDeleteOperation` with no such flag. The Hessian byte counts above are therefore indicative rather than
byte-exact for the shipped framing.

## 3. Which protocol is most efficient

**`VellumHessianClient` over the node's Hessian port**, and the answer is no longer split between what this
repository contains and what a deployment can mount — an earlier draft of this section had to be, and the split
is what got the section rewritten twice.

The port routes per call, and a caller does not choose:

| Call | Wire |
|---|---|
| `headOf`, `acquireLock`, `releaseLock` | binary Hessian RPC at `/rpc` |
| `commit` below 256 operations | binary Hessian RPC at `/rpc` |
| `commit` at or above 256, or carrying a `CommitToken` | framed stream to `/commit-stream` |
| `getChanges` | framed stream from `/changes-stream` |
| `checkout` | NDJSON stream from `/checkout` |

Chatty calls stay cheap, bulk stays bounded, and nothing is buffered as one object graph at either end.
`withStreamThreshold(int)` moves the boundary; it counts operations rather than bytes, so a deployment whose
operations are unusually large should lower it.

**There is now an `update` call**, and this section used to say the opposite. An update was a client-side
composition of `headOf` + `getChanges` costing two round trips — the one cost on a high-latency link that
compression could not touch, since no transport choice changes how many times a client has to ask.

The two calls were never two questions. `getChanges` takes an explicit `to` because its *other* callers are
history queries — the history browser's per-version change sets, "every commit that touched E", the
change-package inspector — and for them an arbitrary closed interval is the whole point. An update has no such
freedom: its interval is always `base → head`. It was spending a round trip to fetch the argument for the next
one. `RepositoryEndpoint.update(projectId, branch, base)` returns both halves as an `UpdateSpan`, and
`HighLatencyTransportBenchmarkTest` now pins it at one; measured at a 50 ms RTT, an update went from ~100 ms of
waiting to 50 ms and a locked sync from ~250 ms to 204 ms.

`headOf` and `getChanges` both stay, and are still the primitives: `headOf` for a cheap liveness poll, `getChanges`
for the history queries whose intervals are arbitrary. What changed is that the composition an update actually
wants is now a call the server can answer in one exchange.

The method carries a **default body that is the old composition**, so this is additive rather than a protocol
break: an implementation that has not been revisited keeps working and keeps costing two. That is also the trap
worth knowing about — a client wired to the new call over a transport that never implemented the route is silently
back to two round trips, with every functional assertion still passing, because the answers are identical and only
the cost differs. `SingleCallUpdateTest` counts HTTP requests server-side for exactly that reason.

### What this section used to say

Until the streaming routes were mounted, this recommended `HybridRepositoryClient` over `HybridRepositoryServer`
with the hedge "for a client that can use it" — and no client could. Both halves were an unadopted island: built
by two tests, by no composition root, and the deployed port buffered every call whole. The hedge was too quiet
to be a warning, and a reader following the recommendation would have gone looking for a mount that was not
there.

Adopting it cost more than mounting it, and the difference is the useful part of the story. The wire worked; what
it lacked was everything that only exists behind a node's front door — it sent no session, it had no edge
controls, and its frames were unbounded. Those are not bugs in the dialect. They are what "not adopted" meant,
and they are invisible to a test that stands the server up on its own socket with one endpoint served to
everybody. See [`HessianStreamingRoutesTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/transport/HessianStreamingRoutesTest.java),
whose cases are one-for-one the properties the pre-adoption tests could not have had.

### The ranking

Given the table in §2: **turn on compression first.** Framing and round trips are what the hybrid routing buys,
and they matter — but they are not where the bytes are. Both ports now have both: §6 measures the compression on
the framed routes, which is what closed the last gap between them.

## 4. What was implemented

`gzip` on the JSON port, both directions, in
[`HttpCompression`](../../repository-core/src/main/java/com/humanfactor/emf/repository/transport/HttpCompression.java).

**Responses.** Two paths, because the port has two. `respondText` compresses any complete body at or above
`MIN_WORTH_COMPRESSING` (512 bytes) when the request's `Accept-Encoding` admits gzip, keeping an exact
`Content-Length` because the compressed bytes are in hand — that covers `/checkout` (which buffers one JSON
object) and `getChanges`. `streamCheckout` compresses `/checkout-stream` too and **stays streamed**: gzip is a
stream format, so the snapshot is deflated a line at a time, still never held whole, and the response stays
chunked with no `Content-Length`.

**Not the event stream.** SSE stays uncompressed, and the reason is flushing rather than chunking: a deflater
holds bytes back until it has a block worth emitting, which is right for a snapshot the client waits for and
wrong for a notification the client is waiting *on*. Blob downloads stay uncompressed too — the store is
content-addressed and blob content is often already compressed.

**Requests.** The client sets `Accept-Encoding: gzip` at the single place every request passes through, and
gzips its own JSON bodies above the same threshold. Response decoding is done in a `BodyHandler`, because
`java.net.http.HttpClient` — unlike most HTTP clients — neither sends the header nor decodes the reply, so
asking for gzip without decoding would turn every response into garbage.

### The ceiling, which is the part that is a security property

Every request-size limit in `RepositoryHttpServer` counts bytes as they are read, through `CappedInputStream`.
Accepting a compressed body without moving the cap **underneath** the decompressor would have quietly converted
every one of those limits into a limit on the *compressed* size — and a few hundred kilobytes of zeros inflate to
gigabytes. So the inflation happens first and the cap second:

```java
new CappedInputStream(
        HttpCompression.inflate(ex.requestBody(), ex.requestHeader("Content-Encoding")),
        maxRequestBytes)
```

`GzipOnTheJsonPortTest.aBodyThatInflatesPastTheCeilingIsRefused` sends ~8 KB on the wire that inflates to 8 MB
against a 64 KB ceiling and asserts a **413** — the same status, at the same byte, as an oversized plain body.
It first asserts the compressed body is *under* the ceiling, because otherwise the test would pass for the wrong
reason.

### What it is worth end to end

Section 2 weighed payloads through the encoders. `PayloadSizeBenchmarkTest` weighs them **on the wire** against a
running server — responses are the bytes that crossed the socket, uploads are the bytes of a request the server
returned 2xx on:

```
elements   share upload               checkout download
1          263 / 203 (1.3x)           215 / 215 (1.0x)
10         1,676 / 264 (6.3x)         1,628 / 235 (6.9x)
100        15,986 / 762 (21.0x)       15,938 / 723 (22.0x)
1000       160,886 / 5,857 (27.5x)    160,838 / 5,809 (27.7x)
```

The single-element checkout is the threshold working: 215 bytes both ways, because nothing under 512 is
compressed. From ten elements up the ratio climbs to **27×**, which is the number that matters on a slow link —
a thousand-element checkout is 157 KB plain and 5.7 KB compressed.

It asserts the *shape* rather than the values, because a wider attribute changes every number: that compression
pays off more as payloads grow, that a large payload clears a 4× floor (measured 27×, so the floor has room), and
that a sub-threshold response is byte-identical whether or not gzip was offered. A regression that switches
compression off fails `GzipOnTheJsonPortTest` in the default build; this is where the magnitude lives.

It is opt-in (`-Dvellum.bench=true`) like its sibling, and therefore **cannot carry a manifest row** — the replay
runs without that property, the test would be skipped, and a skip is not a red. The falsification duty stays with
`GzipOnTheJsonPortTest`, which has three rows.

## 5. What was deliberately not done

- **zstd / brotli.** Better ratios, but a new dependency and content negotiation against a baseline already at
  3–4%.
- **Compressing blobs.** Content-addressed and usually already compressed; inflating before hashing would change
  what the hash identifies.
- **A config key.** The threshold is a constant with its measurement written next to it. A knob nobody can tune
  from evidence is a knob that gets set wrong.
- ~~**Compressing the Hessian port.** It is already dense, and the measured gain over gzipped JSON is ~9%.~~
  **Done, and the reasoning here was wrong in an instructive way** — see §8. "The measured gain over gzipped
  JSON is ~9%" is a true sentence about a different question. It compares *gzipped Hessian* to *gzipped JSON*,
  and was used to decide whether to compress Hessian **at all** — for which the number that matters is Hessian
  against gzipped Hessian, which is 8.1x on a real change set. Two ratios out of one table, and the argument
  reached for the one that was already on the page.

## 6. Compressing the framed routes, and at what granularity

The framed Hessian routes are gzipped in both bulk directions: a streamed commit's request body, and a change
stream's response. The question that took measuring was not *whether* but *where the boundaries go*, because a
framed protocol offers three defensible answers and the intuitive one is wrong.

Measured through the production encoder, on frames built exactly as `HybridRepositoryClient` builds them
([`FrameCompressionGranularityBenchmarkTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/transport/FrameCompressionGranularityBenchmarkTest.java)):

| ops | raw | per-frame | batch-16 | batch-64 | whole stream | whole ÷ raw |
|--:|--:|--:|--:|--:|--:|--:|
| 2 | 427 | 453 | 250 | 250 | 250 | 58.5% |
| 20 | 2,977 | 3,150 | 580 | 444 | 444 | 14.9% |
| 200 | 28,901 | 30,589 | 3,814 | 2,420 | **2,060** | 7.1% |
| 2,000 | 292,717 | 306,357 | 36,338 | 21,470 | **15,920** | 5.4% |
| 20,000 | 2,974,857 | 3,089,148 | 359,888 | 209,521 | 148,428 | 5.0% |

**Per-frame compression is larger than no compression at every size** — 1.04× to 1.06×. An operation frame is
about 150 bytes and gzip's header and trailer are about 20, so the overhead alone eats the gain, and with the
dictionary reset every frame there is nothing left to find. This is the answer that would have been chosen by
reasoning from the protocol's shape rather than from its bytes: per-frame *looks* right for a framed wire,
because it keeps each unit independent and self-describing, which is what framing is for.

**Effectively the whole saving is the shared dictionary.** At 2,000 operations, resetting every 16 frames
reaches 12.4% of the raw bytes and every 64 frames 7.3%, against whole-stream's 5.4% — and the gap widens with
payload size, because a longer stream is a better-trained dictionary. There is no interior optimum to find.

### The objection to one member per stream, and why it does not hold

Compressing the whole stream as one gzip member sounds like buffering the payload, which is precisely what the
framing exists to avoid — and if it were true it would be a good reason to pay for per-frame. It is not true:

- gzip's window is **32 KiB regardless of payload size**, so the deflater's memory is a constant.
- The client drains the deflater after every frame rather than accumulating, so what it holds is a window and
  not the change package.
- The server reads frames **one at a time out of the inflated stream**, so a commit of any size is still bounded
  at both ends.

`FrameCompressionGranularityBenchmarkTest.framesSurviveOneMember` asserts the last point rather than arguing it:
2,001 frames in, one member, 2,001 frames back out.

### No size threshold, which is a decision

The JSON port skips compression below 512 bytes (`MIN_WORTH_COMPRESSING`) because it carries small bodies as
well as large ones. The framed routes have no such threshold, and that is not an omission: **the routing is the
threshold.** A client only reaches `/commit-stream` at or above 256 operations or when carrying a
`CommitToken`, and anything smaller has already gone to `/rpc`. Even the smallest payload that can arrive here —
a two-operation tokened commit — measures 427 → 250 bytes, so there is no size at which compressing this route
loses.

### What it is worth on the wire

Measured against a running node rather than through the encoders, in `HessianStreamingRoutesTest`:

```
upload,   400 ops    42,290 raw framed  →  1,354 gzipped   (31.2x)
download, 300 ops    31,724 plain       →    958 gzipped   (33.1x)
```

The ratio is also the assertion. `HessianStreamingRoutesTest` requires better than 4× in both directions, which
fails for per-frame compression and for none as surely as it does for a regression that switches gzip off — a
floor that only a shared dictionary can clear, chosen so the test discriminates between the three candidates
rather than merely detecting absence.

### The ceiling, again, and in the other order

Accepting a compressed request body means the byte ceiling has to move **underneath** the decompressor, exactly
as it did on the JSON port (§4). `PolicyGuardedServlet.capped` inflates first and caps second:

```java
new CappedInputStream(
        HttpCompression.inflate(request.getInputStream(), request.getHeader("Content-Encoding")),
        policy.maxRequestBytes())
```

Backwards, this fails silently and completely: the cap still refuses at its number, so every test of it passes,
while the number now means *compressed* size and a few tens of kilobytes of repeated frames buy gigabytes of
decoding. `HessianStreamingRoutesTest.aRequestThatInflatesPastTheCeilingIsRefused` sends ~32 MiB of zeros
compressed to well under a megabyte and requires both that the node refuses it and that the port keeps serving
afterwards.

## 7. What is still open

- **`getChanges` compresses; `checkout` compresses; blobs and SSE do not** — that is the whole JSON port.
- **Every route on both ports now compresses except the ones that shouldn't** — SSE, because a deflater holds
  bytes back and a notification channel cannot wait; and blobs, which are content-addressed and usually
  compressed already. §8 covers the last two routes.
- **No RPC request is compressed, and it cannot safely be.** `Accept-Encoding` negotiates the *response*; HTTP
  gives a client no way to learn, before sending, whether a server can decode a compressed *request*. On the
  JSON port that is moot because its server is always ours. On the Hessian port it is not — see §8.
- **The compression is gzip everywhere.** zstd and brotli have better ratios but mean a dependency and content
  negotiation against a baseline that already reaches 3–5%. Unchanged from §5, and now applies to six routes
  rather than two.
- **The edge controls are one class now.** All six routes reach their compression through
  `PolicyGuardedServlet`, which also carries the rate limit, the body ceiling, admission control and the
  caller's correlation id and trace. That was three hand-rolled copies when this note was started; the third
  survived the first extraction because it was not the servlet being edited at the time.
- **Compression and secrets.** App-level compression inside TLS is standard practice (TLS-level compression is
  off by default because of CRIME), but a response that mixed a secret with attacker-influenced data in one body
  would be a BREACH-shaped concern. Vellum's compressed bodies carry model data and version metadata; nothing
  here mixes a token into a compressible response, and it is worth keeping that true.

## 8. The last two routes: RPC and the checkout stream

Three surfaces, three different answers, and the differences are the content rather than an inconsistency.

| Route | Requests | Responses | Threshold |
|---|---|---|---|
| `/commit-stream`, `/changes-stream` (framed) | gzip | gzip | none — the routing is the threshold |
| `/rpc`, `/rpc/projects`, `/rpc/metamodels` | **never** | gzip | 512 bytes |
| `/checkout` (NDJSON) | n/a — a GET | gzip | none — length unknown, and it is the biggest response |

Measured on the wire against a running node, in `HessianPortCompressionTest`:

```
rpc getChanges, 400 ops      8,858 plain  →  1,090 gzipped   (8.1x)
checkout, 500 elements      55,814 plain  →  2,833 gzipped  (19.7x)
```

### The RPC threshold, which the framed routes did not need

`/rpc` carries `headOf` and the two lock calls as well as a change set, so it is the one route on this port
where a reply can be smaller than gzip's own header and trailer. The framed routes have no threshold because
nothing small reaches them — the client routes it to `/rpc` instead — and this is the route it gets routed *to*.
So the JSON port's 512-byte `MIN_WORTH_COMPRESSING` applies here and only here.

Applying it costs something worth naming: the reply is marshalled into memory so its size is known before
anything is written. That is a real cost and a small one *on this route specifically*, because a Hessian
skeleton already materialises the whole reply object graph before it serialises a byte — buffering the encoding
adds one copy of something already in heap rather than turning a streamed response into a buffered one. On the
framed routes the same change would have destroyed the property they exist for, which is why they compress
without measuring first.

### Why no RPC request is compressed

Not an omission, and not a threshold decision: **HTTP has no way to ask.** `Accept-Encoding` negotiates what the
server may send back. Nothing tells a client, before it sends, whether the server can decode a compressed
request — so compressing one is unilateral and fails outright against a server that cannot.

On the JSON port that is safe, because its server is always ours. On this port it is not. A documented
deployment mounts **Caucho's own `HessianServlet`** through an Eclipse-Transformer-ported jar
(`TransformedHessianServer`), and it will never inflate. The first version of this work compressed RPC requests
and failed exactly the way that shape fails:

```
HTTP 500: java.io.IOException: 0x1f is an unknown Hessian message code
```

`0x1f` is gzip's first magic byte reaching the Hessian decoder — a missing feature one layer up, reported as a
codec fault. Two of the four hosts that serve this port are ours and now inflate a compressed request if one
arrives, so a client that knows what it is talking to may do it; the default cannot assume it. The framed routes
have no such constraint and do compress their uploads, because Caucho's servlet does not serve them at all.

### The checkout stream

No threshold, for the two reasons the JSON port's own checkout stream has none: the length is not known before
it streams — the whole point is not to build the snapshot as one body — and it is the single largest response
the node serves. It stays streamed, deflated a line at a time, chunked with no `Content-Length`.

### The correction this measurement forced

§5 listed "compressing the Hessian port" under *deliberately not done*, with the reason that it is already dense
and "the measured gain over gzipped JSON is ~9%". That sentence is true and it answered a different question.
The ~9% compares **gzipped Hessian to gzipped JSON** — a transport-choice number. The number that decides
whether to compress this port at all is **Hessian against gzipped Hessian**, which is 8.1× on a real change set.
Both come out of the table in §2; the argument reached for the one already on the page. Hessian is dense per
value and still repeats a field name per object, which is precisely what a dictionary is for.
