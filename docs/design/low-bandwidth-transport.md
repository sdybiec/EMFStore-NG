# Vellum on a low-bandwidth, high-latency link

Measured, not argued. Every number here came from a probe against the real `WireCodec`/`Json` encoders and the
real transports; where a claim could not be measured it says so.

## 1. Three costs, and Vellum had already paid two

A bad link charges three separable things, and it is worth keeping them apart because the fixes are unrelated.

**Round trips.** Already pinned, as protocol invariants rather than as advice.
[`HighLatencyTransportBenchmarkTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/client/HighLatencyTransportBenchmarkTest.java)
asserts them: an offline edit costs **0**, a commit **1**, an update **2** (`headOf` + `getChanges`), a locked
sync **5** (`acquireLock` + `headOf` + `getChanges` + `commit` + `releaseLock`). Editing is free regardless of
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

**There is still no `update` call**, on this port or any other. An update is a client-side composition of
`headOf` + `getChanges`, which is why `HighLatencyTransportBenchmarkTest` pins it at two round trips. No
transport choice changes that, and it is the one cost on a high-latency link that compression cannot touch.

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
and they matter — but they are not where the bytes are. Compression is on the JSON port; the Hessian port is
where the framing is. Neither has both yet (§6).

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
- **Compressing the Hessian port.** It is already dense, and the measured gain over gzipped JSON is ~9%.

## 6. What is still open

- **`getChanges` compresses; `checkout` compresses; blobs and SSE do not** — that is the whole JSON port. The
  Hessian port is uncompressed, and compressing it would buy the ~9% the table above measures over gzipped JSON.
- **The two ports have opposite halves of the answer.** The JSON port compresses and does not frame the Hessian
  routes; the Hessian port frames and does not compress. A client on a bad link currently picks which of the two
  costs it would rather pay. Compressing the framed routes is the obvious next step and is not done: gzip is a
  stream format, so it composes with framing in principle, but a frame is already a bounded unit and the right
  granularity to compress at — per frame, per response, or not at all — is a measurement nobody has taken.
- **Compression and secrets.** App-level compression inside TLS is standard practice (TLS-level compression is
  off by default because of CRIME), but a response that mixed a secret with attacker-influenced data in one body
  would be a BREACH-shaped concern. Vellum's compressed bodies carry model data and version metadata; nothing
  here mixes a token into a compressible response, and it is worth keeping that true.
