# Remote cursor sync — draft

Status: implemented 2026-11-23 after the notify-and-pull refactor. Other tabs'
carets and selections are shown with a server-assigned colour and user label.
Implementation: `hpm.collab.cursors`, `POST /collab/:id/cursors`,
`client/src/cursors.js`. The design below is retained as background; differences
and remaining limits are listed here and in `unimplemented.md`.

- Cursors are a separate atom, mapped synchronously by an authority watch under
  the document lock. Hyper renders its snapshot in a `cursors` prop alongside
  `head`; cursor movements do not change the authority or serialize its log.
- Sender: inverse mapping through pending steps, 80 ms throttle, one request at
  a time, fresh-position heartbeat every 10 s; no retry of an old position.
- Receiver: maps through pending local steps; preserves mapped decorations
  while waiting for a newer-version packet to catch up. Older packets are ignored.
- `pagehide`/dispose sends a best-effort removal; focus/visibility loss hides
  the cursor. A daemon sweep every 5 s expires cursors after 30 s without an
  update. No Hyper teardown hook is installed.
- Demo identity is the server's `Anonymous`; colour is chosen from a fixed
  palette using the instance id. At most 100 peers per document, 4 KiB POST
  bodies. There is no authorization or per-instance rate limit.
- Widget caret + inline selection decoration, styled inside the shadow root.
  Labels do not fade. IME behavior is not verified.
- Tests: inverse/pending mapping, older/future/epoch filtering, clamping,
  decoration mapping, sender serialization/coalescing, server mapping/deletion,
  epoch reset, expiry, and HTTP identity/origin/body limits. Headed browser:
  caret and range shown across tabs, range stays on the same text after an
  insertion before it, closing the other window removes its caret.

## Historical design rationale

The following compares notify-and-pull with the earlier feed protocol, not the
current implementation.

## Why build it on notify-and-pull

Cursor state is *latest-value-wins*: a dropped or coalesced update is harmless
when a newer one follows. That matches Hyper's re-render model. Document steps
are the opposite — none may be lost — and are what the current replayable-feed
architecture exists to protect.

In the current architecture, cursors would have to share that machinery:

- In the document's reactive region, every cursor move in any tab re-renders the
  region for every tab, serialising the whole `feed` (steps + outcomes) and
  running the editor's feed handling. A separate region still shares the tab
  state and update path.
- Cursor updates sent as Hyper actions join the same per-tab action queue as
  `pm-submit`. From reading Hyper v0.3.0's source (not measured): actions run one
  at a time per tab under a lock, and unconfirmed actions are re-sent. Frequent
  cursor actions could therefore delay edit submission.
- Ack/outcome bookkeeping would have to learn to ignore cursor traffic.

After the refactor, Hyper only carries replaceable state:
`{doc-id epoch version}` plus a cursor map. Steps travel over explicit HTTP
endpoints, so cursor traffic cannot block or reorder them.

## The hard part: positions are relative to a document version

A ProseMirror position means nothing without the document it indexes. This is
independent of the transport and must be solved in either architecture.

### Sender

The local selection is in the *local* document, which includes unconfirmed steps.
Before sending, map it back to the last confirmed version:

```js
const {version, unconfirmed} = collab state;          // getVersion / sendableSteps
const back = new Mapping(unconfirmed.map(s => s.getMap())).invert();
anchor' = back.map(sel.anchor, -1); head' = back.map(sel.head, -1);
send {instance, epoch, version, anchor', head'}
```

Positions inside text the sender typed but the server hasn't accepted map to the
edge of that insertion. Acceptable: the sender's caret briefly appears at the
start or end of their unsent text in other tabs.

### Server (recommended: keep cursors at head)

A separate atom, **not** the authority and never the step log:

```clojure
{doc-id {instance {:user "…" :color "#…" :epoch "…" :version 47
                   :anchor 12 :head 18 :seen-at 1732350000000}}}
```

- **Update:** accept a cursor only for the current epoch and only when
  `version ≤ head`. If `version < head`, map anchor/head forward through the
  steps `version..head` from `authority/steps-since` (`pm.transform/get-map`,
  `pm.transform.map/map-pos`) and store at head. Reject when the log has been
  truncated past `version` (gap); the client sends a new cursor after catching up.
- **On each accepted batch:** map every stored cursor through the batch's step
  maps and set their version to the new head, so all stored cursors are at head.
  This is the main reason to do mapping on the server: clients then never need
  historical step maps.
- **Epoch change:** drop all cursors for the document.
- **Expiry:** drop on tab disconnect (Hyper teardown) and after a TTL (e.g. 30 s
  without an update); clients resend periodically while focused.
- Clamp mapped positions into `[0, doc.content.size]`. Validate before storing:
  integer positions, user/colour from the server session, never from the client.

Mapping every cursor on every batch is O(cursors × steps). Fine for a demo-sized
number of tabs; measure before using with many users.

### Receiver

The cursor map is rendered as a Hyper prop alongside the version descriptor.
For each remote cursor (excluding its own instance):

1. `cursor.version === local confirmed version`: map through the local unconfirmed
   steps (`Mapping(unconfirmed.map(s => s.getMap()))`, assoc 1 for head).
2. `cursor.version > local version`: the tab is behind. Keep the last displayed
   position, trigger a catch-up pull (option 1's version check already does), and
   remap after it applies.
3. `cursor.version < local version`: can happen if the cursor prop and document
   notifications arrive out of order. Ignore it until a newer cursor arrives, or
   keep a short ring of recent confirmed step maps per version for mapping
   forward. Server-side head mapping makes this rare; start by ignoring.

Clamp, then resolve with `TextSelection.between` semantics so a mapped position
in a non-text spot snaps to a valid place.

### Display

A ProseMirror plugin whose state is the remote cursor set, updated by a
transaction meta (`tr.setMeta(cursorKey, cursors)`) and mapped through local
transactions with `DecorationSet.map` between updates:

- caret: `Decoration.widget(head, el, {key: instance, side: …})` with a coloured
  bar and name label;
- selection: `Decoration.inline(from, to, {style: background colour})` when
  `anchor ≠ head`;
- name label fades after a few seconds of inactivity.

Styling must be in CSS adopted by the shadow root (`page-head` CSS is copied in).
Widgets must not be editable or focusable and must not break IME composition.

## Sending policy

- Send on selection change and on focus, throttled (≈ 50–100 ms), plus a
  heartbeat (≈ 10 s) while focused. On blur, send `{hidden true}` or let the
  cursor expire.
- Transport: a small POST endpoint (or a Hyper action if it is proven not to
  delay edits). A lost update is fine; never retry old positions.
- Do not send while recovering or in draft mode.

## Hyper rendering

- Put cursors in their own reactive region or prop so cursor changes don't
  re-render anything else. Use Hyper-generated (tab-scoped) region IDs; an
  explicit shared ID caused the earlier cross-tab watch collision.
- Coalescing is acceptable: only the newest map matters. Hyper's default 16 ms
  render throttle naturally bounds the update rate.
- A server-side throttle may still be needed: with N tabs typing, every cursor
  change re-renders the cursor region in all N tabs.

## Privacy and security

- Cursors reveal what someone is looking at and when; show only to users who can
  read the document.
- Identity and colour come from the server session, never the client payload.
- Bound payload size and update rate per instance.

## Alternatives

- **Dedicated WebSocket** (review option 2): better for many users or high update
  rates. The version/mapping model above carries over unchanged.
- **Yjs awareness**: solves this out of the box but implies the Yjs authority model
  (review option 4), which gives up JVM validation of every step.

## Test plan (when implemented)

- Unit (JS): sender inverse mapping through unconfirmed steps; receiver mapping
  through local pending steps; future-version cursor held; older ignored;
  clamping at document ends; deleted ranges collapse sensibly.
- Unit (JVM): cursor store maps stored cursors through accepted batches; rejects
  wrong epoch/future version/truncated base; epoch change clears; expiry; identity
  from session.
- Headed browser (`agent-browser --headed`): two tabs show each other's caret and
  selection; typing before a remote caret shifts it correctly; remote cursor
  survives local unconfirmed typing; closing a tab removes its cursor; IME
  composition unaffected by incoming decorations.

## Open questions

- Show users' cursors from their other tabs, or only one per user?
- TTL and throttle values; behaviour for hidden (background) tabs.
- Whether to expose cursors through Hyper props or a dedicated stream once user
  counts grow.
