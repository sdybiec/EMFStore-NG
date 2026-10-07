# Real-time collaboration: what is live, and what is not

*For anyone building a collaborative UI on Vellum, and for anyone whose users have asked why it does not feel
like a shared text editor.*

Vellum has **two** real-time channels, with different shapes and different guarantees, and the first useful thing
to know is that neither of them carries model content:

| Channel | Direction | Carries | Guarantee |
|---|---|---|---|
| **Version events** (SSE) | server → client | "a commit landed on this branch" | best-effort, at-most-once |
| **Presence** (WebSocket) | bidirectional | who is here, and where they are pointing | best-effort, at-most-once, TTL-healed |

Each has its own design note — [realtime-pubsub-notifications.md](realtime-pubsub-notifications.md) and
[presence-websocket-channel.md](presence-websocket-channel.md). This is the note about **how they compose**, and
about the boundary they jointly define.

---

## 1. The boundary: this is not live co-editing

Users arriving from a shared document editor expect keystrokes to flow. They do not here, and that is
architectural rather than unfinished.

> The authoritative path is **commit, merge, version**. Everything real-time is *awareness* around that path —
> a notification that something landed, and a pointer to where someone is. Model content moves only over the
> sealed, ACL-gated pull path.

That has a precise consequence: no operational transform, no live character-merging, and no live shared
document state. The merge engine reconciles committed change packages, and it is the only thing that reconciles
anything.

The one qualifier worth stating so it is not mistaken for a contradiction: there *is* an opt-in convergent-merge
policy for selected features (see [join-merge-policy-seam.md](join-merge-policy-seam.md)), which resolves those
features by a join rather than flagging a conflict. That is a **merge policy** running at reconcile time. It is
not a live transport, and it does not make the system a co-editor.

What you can build on the channels as they are: "Ana is also in this model", "Bob just committed — refresh?",
live cursors where a text-capable editor exists, and a badge on a project that has moved on. What you cannot
build without something new: two people typing into the same sentence.

## 2. Push pointers, never payloads

The version-event and presence channels obey one rule, and it is the rule that keeps them cheap and keeps the ACL
honest:

**A frame carries identity, a node id, and a timestamp — never model content.**

*(A third channel — speculation, §6 — is the one legitimate exception, because for it the content is the payload
and there is nothing to pull. It is a separate endpoint behind a separate flag for exactly that reason. Read this
section as a statement about these two, which is how it was written and still how it holds.)*

The best illustration is how presence got *finer* without the wire changing. Presence carries a `structureNode`
pointer that the server never interprets, and character-level cursors were added by encoding the caret **into
that same opaque string** — `element`, `element#42`, or `element#10-25` for a selection range.

> Because the pointer stays opaque to the server — a caret is a location, not content — this needed **no wire,
> hub, or relay change.** Only the client parses the finer form.

Element-level matching still works, so a caret-bearing peer keeps its "also here" on the element for any client
that does not care about carets. And the parse is deliberately lossless in the awkward direction: an element id
that itself contains `#`, or a suffix that is not a caret spec, reads back as a bare element with no caret.

**When you need more resolution, look first at whether the existing opaque field can carry it.** A format the
server does not interpret is a format you can refine unilaterally.

## 3. Auto-update never merges silently, and never interrupts

A version event does not apply anything by itself. An auto-updater watches the branch and runs the ordinary
update, and two rules govern what happens next.

**It never merges silently.** Update applies non-conflicting incoming changes; when local pending edits conflict
it returns `CONFLICT` with the workspace **untouched**, and the event carries that so the UI can open a merge
interface. A real-time channel does not get to make merge decisions that the synchronous path would have asked
about.

**It asks whether now is a good moment.** Before touching the model, the updater consults an admission policy.
The default says yes always; the safe default for a live-editing workbench says no while the user has pending
edits or an open composite — so a peer's commit never lands in the middle of an in-progress change. The update
is *deferred*, an event fires saying so, nothing is applied, and it is re-attempted once the user commits or
reverts, or on an idle re-check.

One detail there is worth copying wholesale:

> Only the latest deferred trigger is kept. A burst of peer commits collapses to **one** catch-up update — which
> is what a single update does anyway.

Queueing deferred triggers would mean N updates for N peer commits, each doing what the last one already did.
Coalescing to "there is work to catch up on" is both cheaper and more correct.

## 4. Presence is an opt-in, and the client probes for it

Presence is a server opt-in, so a client cannot assume it exists. It **feature-probes from the connection
result**, and the interesting part is which failure counts as good news:

| Outcome | Means |
|---|---|
| Handshake succeeds | Presence is available |
| Handshake reaches the server and is **READ-denied** | Presence *is* available — just not for that project |
| Any other connect failure | Presence is unavailable; show none |

An access denial proves there was something there to deny. Anything else — refused connection, missing endpoint,
protocol error — is indistinguishable from "this server does not do presence", so the client shows nothing. That
is the quiet, safe default: **a collaboration feature that half-works is worse than one that is visibly absent**,
because a stale "nobody else is here" is a claim, and an empty presence bar is not.

## 5. Authenticating a channel that cannot send a header

A browser's `EventSource` and `WebSocket` cannot set a request header, so neither can present the session id the
way every other call does. The naive fix is to put the session id in the query string, and that fix is wrong:
URLs land in logs, proxies, referrers and browser history, and the session id is durable.

So each open mints a **short-lived stream ticket** and connects with that instead. The durable session id never
appears in a URL.

This is worth remembering as a shape rather than a detail: **when a platform limitation pushes a credential into
a less-protected place, send a different credential rather than the one you have.** Shortening the lifetime of
what leaks is the whole mitigation.

## 6. The frontier that found its source, and the rule it had to break

There is an overlay of a peer's *uncommitted* operations, so a local user can watch a change forming before it is
committed. It knows how to apply speculatively, how to reconcile against whatever the server actually recorded on
the peer's commit (which may differ from the preview), and how to drop with no trace if the peer abandons.

For a long time **it had no live source**, and this section said so — because a class that models a feature is easy
to mistake for the feature. It has one now: a third channel, a WebSocket at `/speculation/{id}`.

**It is the first thing here that breaks §2.** An uncommitted operation *is* the content, and there is nothing to
pull, because it was never committed. So "push pointers, never payloads" cannot hold for it, and the honest move
was not to weaken the rule but to put the exception somewhere it can be refused:

- **A separate endpoint behind a separate flag.** The presence socket was already there, already READ-gated,
  already re-authorizing on the heartbeat, already severed on revocation — and reusing it would have made "show me
  who else is here" and "fan out everyone's work-in-progress" the same decision, with no way to want the first
  without the second. `vellum.speculation.enabled` is off by default and independent of `vellum.presence.enabled`.
- **The server still never interprets it.** It reads the envelope and relays the payload as an opaque JSON value,
  the way it relays an opaque presence pointer. Syntax, never semantics.
- **Node-local, always.** The fleet presence relay publishes each change into a shared database table. Uncommitted
  content in a durable table would break both of the overlay's load-bearing promises at once — never persisted, and
  an abandoned edit leaves no trace — in the one place a trace is permanent. So peers on another node see each
  other's presence and not each other's previews. A real limitation, and the alternative is worse.

**And loss stops being free.** Everything else here is safe to lose because it is an absolute snapshot or a pointer
to something pullable. A speculative operation is an increment: drop one and the preview is not stale, it is
*fabricated* — a complete, plausible rendering of an edit that never happened. Hence numbered frames, a receiver
that drops the preview on a gap, a reconnect that resets both directions, and a server that announces its own
refusals instead of swallowing them. **When a channel carries increments rather than snapshots, "best-effort"
has to mean fail-closed, not fail-quiet.**

### What it shows, and the premise that nearly left that unbuilt

The display stayed "not built" one release longer than it needed to, on the reasoning that it wanted *an editor
with somewhere to render a foreign in-progress change* — and this workbench's EMF editors are tree/form editors
with nowhere. That reasoning was taken from the Google-Docs picture of the feature, and it ruled out the best part
of it.

A tree editor cannot paint a peer's model state. It can say **who** is editing, **what** they are changing, and
**whether their in-flight change collides with your own pending edits** — and the third is the thing this channel
can tell a user that presence cannot. Presence says ana is on this element; two people can sit on one element all
day without conflicting, and two people editing different features of it do not conflict either. Only running the
merge says whether *these particular changes* collide, and only this channel has the other side's changes before
they are committed.

So the display is the §10.6 rebase run under an **abort** policy, and the abort is the finding rather than the
failure. On the update path an abort means stop, a human must resolve this. Here nothing is being applied, so it
means *warn*. A resolving policy would have been the obvious alternative and is the wrong one: it picks a winner
nobody chose and returns a clean-looking preview, concealing precisely what the user needed to see.

**The general shape, which is the part worth carrying:** when a feature seems to need a capability you do not
have, check whether the capability was in the requirement or only in the picture you had of it. Most of the value
here was in the half that needed no new editor at all. What genuinely still waits on one — painting the peer's
edit as model state, and remote carets — is now a much smaller remainder than "the display".

## 7. Fleet and lifetime

Neither channel is a delivery guarantee. No acknowledgements, no durable per-subscriber queues, nothing
persisted, nothing audited — **presence is the exact opposite of the merge audit trail**, and leaves no trace by
design.

That is what makes both channels safe to lose. A dropped stream is a non-event because pull stays authoritative:
a client that misses a version event finds out at its next update, and a client that misses presence frames shows
a slightly stale "also here" until the next one or until a TTL heals it.

**Build the UI so a missed frame is invisible.** Anything that would be wrong rather than merely late if a frame
went missing belongs on the pull path instead.

## 8. For an adopter

1. **Two channels, two jobs.** Version events say *something landed*; presence says *someone is here*. Neither
   carries content.
2. **Never treat a real-time frame as authoritative.** Re-read through the pull path.
3. **Defer updates while the user is mid-edit**, and coalesce the deferred ones.
4. **Surface a conflict; do not resolve it on a timer.** An auto-update that merged silently would be making the
   user's decision while they were not looking.
5. **Expect presence to be absent** and show nothing when it is — an empty presence bar is honest, a stale one is
   not.
6. **Do not promise live co-editing.** If your product needs it, the missing piece is a bidirectional frontier
   channel, not a setting.
