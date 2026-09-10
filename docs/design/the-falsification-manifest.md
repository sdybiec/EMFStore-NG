# The falsification manifest

*For anyone adding a test to this repository, and for anyone deciding whether its green build means anything.*

[Proving a test earns its place](proving-a-test-earns-its-place.md) is about the *practice*: break the code on
purpose and watch the test fail, because a test that has never been seen to fail is a claim, not a check. This
note is about the **machinery that keeps that practice from evaporating** — a tab-separated file of injections
that a tool can replay, so "we watched this fail" survives the afternoon it was true.

---

## 1. What a row is

One row per proven falsification. Nine columns:

| Column | |
|---|---|
| `id` | a name to replay it by |
| `subject` | the test that must go red — `SomeTest#aMethod`, or a whole class |
| `module` | where to run it |
| `install` | the module to install first when the patched code is not the tested code, or `-` |
| `file` | what to break |
| `anchor` | the exact line to replace |
| `replacement` | what to put there instead |
| `expect` | a string the failure output must contain |
| `verified` | the date the replay last passed |

Replaying it means: inject `replacement` in place of `anchor`, run `subject`, and require the run to fail **with
`expect` in its output**. `docs/design/tools/replay-falsifications.py` does exactly that, by id or over
everything.

The last column is the point of the whole file. **A row is a claim that someone watched this fail**, and the
date is when that was last true.

## 2. Three outcomes, not two

A replay reports `ok`, `GREEN`, or `WRONG-REASON`, and the third is what makes the file honest.

- **`ok`** — the test went red naming the recorded reason.
- **`GREEN`** — the injection did not fail the test at all.
- **`WRONG-REASON`** — it failed, but not with the recorded `expect`.

`WRONG-REASON` matters because a test that fails for an unrelated reason looks exactly like a test that caught
the defect, if all you check is red versus green. Something else broke first, and the check you were relying on
never ran.

And a `GREEN` is deliberately **not** reported as "the test stopped catching its defect". That is equally what a
broken experiment looks like — the anchor no longer reaching the code it was aimed at, a rename, a refactor.
The tool reports what it saw and leaves the diagnosis to a person.

## 3. Anchors, not patches — and why

A row could have stored a diff. It stores a line to match instead, and the reason is about **how each one
dies**.

> A diff goes stale on any nearby edit and does so *silently*. An anchor also goes stale — but its decay is
> cheap to detect: the anchor either still occurs exactly once in the file, or it does not.

`FalsificationManifestTest` asks that on every build, without compiling or running anything. The design does not
make an injection immortal; it makes its death **immediate and loud**, which is the property that was missing.

Breaking an anchor is not a mistake — code moves — but it is paid for in the same commit. Ask before instead of
after:

```sh
python3 docs/design/tools/replay-falsifications.py --anchors [path ...]
```

With no paths it reports on everything you have changed, and `git config core.hooksPath .githooks` makes it run
on every commit.

## 4. What the build enforces without running anything

`FalsificationManifestTest` holds the file to its own claims on every ordinary build:

- every anchor resolves **exactly once** in its file;
- `replacement` differs from `anchor`, so a row cannot inject nothing;
- `expect` is non-blank, so a row cannot pass on any failure at all;
- the module exists, and the `subject` names a **test method that exists**;
- the subject scan actually found the sources it searched — a population floor, because a scan that finds
  nothing otherwise passes;
- the readiness checklist's quoted row count still matches the file.

## 5. What a row costs, and when it is worth it

**Every row is about fifteen seconds of every full replay, forever.** The file went from 107 rows to 191 in two
days once — roughly twelve minutes a day added to an audit nobody had agreed to lengthen — because adding a row
is easy and nothing asked whether the row was worth it.

So the file states the test for adding one:

> A row earns its seconds when the test could stop catching its defect **silently**.

That is rarer than it feels. In this file's whole history exactly one row has decayed for a real reason —
`clientkit-validator-join`, whose subject was rewired onto a different production path so the injection stopped
reaching the code it was aimed at. A test whose assertion names the defect directly, over a subject nothing is
moving, decays slowly, and a row on it mostly buys reassurance. **A row on a seam several callers reach by
different routes buys a great deal.**

The ceiling is enforced rather than hoped for: the guard fails when a full replay's budget would exceed sixty
minutes, and its failure message says what the legitimate moves are. Raising it is one of them; not asking is
not.

## 6. The one place where being wrong looks like being right

The replay tool has a **skip rule** — it decides which rows do not need re-running because nothing they depend
on has moved. That is what keeps a full replay affordable, and it is also the single most dangerous piece of the
apparatus:

> A bug in the skip rule can only cause a row to be skipped that should have been replayed, and the report then
> reads *skipped* rather than anything red.

Everywhere else in this machinery, being wrong produces a failure. Here it produces silence. So the rule is
checked directly rather than trusted: `--self-test` runs it against a real manifest row and against the one
decay this file has on record, costing a checkout and a second, and CI runs it.

## 7. Reading a replay report

| You see | It means |
|---|---|
| `N reproduced, 0 not` | every row replayed is still a claim someone can stand behind |
| `GREEN` on a row | either the test stopped catching it, or the injection stopped reaching it — read the anchor first |
| `WRONG-REASON` | something else broke before the check you were testing; treat as unproven |
| an anchor failure at commit time | code moved; re-anchor on a line that still exists and replay that row |

A row whose address has rotted proves nothing, **and says nothing about it** — which is the whole argument for
keeping the addresses checkable.
