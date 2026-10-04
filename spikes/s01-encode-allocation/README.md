# s01 — where the blob encode's allocation goes

A throwaway driver that answers one question with an instrument instead of a hypothesis: **which classes does
`BinaryVersionCodec.encodeTo` allocate, and from which call site?**

## Why it exists

D-216 measured a 746,447-byte blob's encode at 6,062,010 bytes of allocation, removed about 2.5 MB of buffer
copies, established that the walk over an element's accessors is free (0.05× the blob), and recorded the
remaining **~3.5 MB as "in the writes themselves" and unexplained** — after three hypotheses had been refuted
(`writeUTF` allocating per call; `ModelElement`'s accessors copying; buffer management), and deliberately rather
than guess a fourth time. Its own note says JFR inside a surefire fork gave 400 samples and they were swamped by
class loading.

So: a JVM of its own, with **small fixed TLABs**, which is the whole trick. `jdk.ObjectAllocationInNewTLAB`
fires once per TLAB, so a 2 KiB TLAB turns 3.5 MB of allocation into roughly 1,700 samples instead of ten. A
test cannot ask for a different JVM, and a script inside the build that did would be a second build system —
hence a spike, and hence not a reactor module.

## The answer, first run

```
==== the encode, 4,601 elements, a 746,447 byte blob ====
  to a sink that keeps none: 3,859,856 bytes  (5.2x the blob, 838 per element)

  class                                     bytes/encode   share  per el  first frame of ours
  java.util.LinkedHashMap$Entry                  1998474   43.0%     434  InMemoryModelElement.deepCopy:144
  java.util.LinkedHashMap$LinkedEntryIterator      852960   18.3%     185  InMemoryModelElement.deepCopy:139
  java.util.ArrayList                              628502   13.5%     136  InMemoryModelElement.deepCopy:144
  [Ljava.util.HashMap$Node;                        266927    5.7%      58  InMemoryModelElement.deepCopy:144
  java.util.ArrayList$Itr                          260155    5.6%      56  BinaryVersionCodec.writeElement:976
  [Ljava.lang.Object;                              204756    4.4%      44  InMemoryModelElement.deepCopy:144
  java.util.LinkedHashMap                          203446    4.4%      44  InMemoryModelElement.deepCopy:142
  java.util.LinkedHashMap$LinkedEntrySet           150928    3.2%      32  BinaryVersionCodec.writeElement:973
  InMemoryModelElement                              85647    1.8%      18  InMemoryModelElement.deepCopy:137
```

**91% of the encode was `deepCopy`.** `writeVersion` asked the snapshot for `state()`, and `Snapshot.state()`
deep-copies the whole project — so every encode built a second complete object graph in order to read it, and
did it twice per insert, because `sizeOf` runs the same writer into a counting sink to get the length before
`encodeTo` writes the bytes. The remainder was never in the writes.

The fix is one word, `stateOwned()`, and after it the same run reads:

```
  to a sink that keeps none: 607,008 bytes  (0.8x the blob, 131 per element)

  java.util.LinkedHashMap$LinkedEntryIterator        71180   40.3%      15  BinaryVersionCodec.writeElement:980
  java.util.ArrayList$Itr                            67993   38.5%      14  BinaryVersionCodec.writeElement:989
  [Ljava.lang.Object;                                37241   21.1%       8  InMemoryProject.elementIds:49
```

Every remaining byte is accounted for: the map and list iterators `writeElement` opens per element, and the id
list `elementIds()` snapshots once. Nothing is left unexplained, which is what D-216 wanted.

## Reading the numbers

The two totals are **not** meant to agree, and it is worth knowing why before trusting either. The
`getThreadAllocatedBytes` figure is the total; the JFR figure attributes each new TLAB's whole size to the
allocation that triggered it, and ignores everything allocated between triggers. So the histogram is for
**shares and call sites**, and the thread counter is for **totals**. Before the fix JFR over-counted
(4,652,064 against 3,859,856) and after it under-counted (176,416 against 607,008); the shares were right both
times, which is all that was being asked of it.

## Running it

```sh
mvn -o install -DskipTests
mvn -o -pl repository-integration-tests dependency:build-classpath \
    -Dmdep.outputFile=/tmp/it-cp.txt -Dmdep.includeScope=test
CP_FILE=/tmp/it-cp.txt ./run.sh          # BOOKS=4000 ITERATIONS=20 by default
```

The fixture is the integration tests' own `GutenbergFixture.small(4000)` — the same corpus D-216 measured, so
the before-figures here are comparable with that entry's rather than merely similar to them.

The guard that keeps the fix is `TheEncodeCopiesNothingTest` in `repository-server`; this driver is archaeology
and is not run by the build.
