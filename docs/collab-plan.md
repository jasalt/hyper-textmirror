# Collaborative ProseMirror on Hyper: plan

Status: native authority, delivery, Hyper actions, seamless editor and the Vite client
bundle are implemented. Headed-browser checks cover two tabs, editing, undo and
unrelated-render preservation; see `integration-testing.md` for evidence and remaining
gaps. Persistence and presence are not built. Targets Hyper v0.3.0 (`e3ebe1a`), prosemirror-state 1.4.4,
-view 1.43.0, -model 1.25.13, -transform 1.12.7, -collab 1.3.1.

## Principles

- **The server owns accepted changes, and the browser owns typing.** Local transactions apply
  straight away. The server decides the order of steps, validates them, and publishes them.
- **Each piece of state has one owner:**

  | State | Owner | Lives in |
  |---|---|---|
  | Document, version, step log, request outcomes | Document authority | per-document atom (`hpm.collab`) |
  | Applied version and pending outcomes for each editor instance | Delivery | `h/tab-cursor [:pm doc-id]` |
  | EditorState, unconfirmed steps, selection, undo history | Browser | `pm-editor` component |
  | Remote selections | Presence | per-document atom, separate (phase 7) |

- **Attributes carry replayable state, not messages.** Each render describes everything the
  client still needs. Renders that get coalesced or dropped lose nothing.
- **Actions are requests, and outcomes are state.** Results go back through tab state, keyed by
  request id. The client never treats "the version changed" as "my request finished."

## Architecture

```
browser tab                                   JVM (Hyper)
┌─────────────── pm-editor (defc, seamless) ┐
│ EditorView + collab plugin                │  pm-hello  ─▶ delivery/hello!      ─┐
│ session: instance-id, in-flight request   │  pm-submit ─▶ authority/submit!     │ tab-cursor
│                                           │  pm-ack    ─▶ delivery/ack!         │ [:pm doc-id]
│ feed attr ◀── h/reactive [doc*, tab*] ◀───┼──────────── delivery/feed  ◀───────┘
└───────────────────────────────────────────┘             authority (doc atom, lock, native step apply)
```

### One shared ProseMirror build

A separate Vite library build in `client/` uses `client/src/schema.js`:

- `resources/public/pm/editor.js` contains model, state, view, transform, collab, the schema
  and the client protocol (below). The component loads it with `{:require [["/pm/editor.js" :as pm]]}`.
  Everything comes from one bundle, so there is only one copy of `prosemirror-model` and its
  `instanceof` checks work.
- The JVM uses `pm.schema.basic` and native steps from `prosemirror-clj`; it does not load
  an authority JS bundle. Tests compare the client package pins and model-relevant schema
  spec to the native library.

`prosemirror-view/style/prosemirror.css` goes into `page-head`. Hyper copies head styles into the
shadow root when the element connects.

### Document authority (`hpm.collab.authority`)

```clojure
{:epoch "uuid"            ; document incarnation; changes on restore/compaction reset
 :schema-version 1
 :version 47
 :doc {...}               ; ProseMirror JSON at :version
 :log-base 0              ; version of the first retained step
 :log [{:step {...} :client-id "instance"}]          ; steps log-base..version
 :requests {"req-id" {:digest "sha256" :outcome {...}}}}  ; bounded (LRU / TTL)
```

`(submit! doc-id {:request-id :instance :user :epoch :version :steps})` runs under a lock for
that document:

1. A known `request-id` with the same digest returns the stored outcome. The same id with a
   different digest returns `conflict`.
2. Authorize the user, which returns `forbidden` on failure. Then check `epoch` and
   `schema-version` (`wrong-epoch`) and `version = current` (`stale {:current v}`).
3. `step-from-json` → attribute guard → `apply-step` for each step → `check`, plus size limits. If any step fails, the whole batch is rejected as `invalid {:reason}`.
4. Append the steps with their client id, set the new doc and version, and record the outcome.
5. Persist (phase 6), then publish. Watchers only ever see committed state.

Outcome: `{:request-id :status "accepted"|"stale"|"invalid"|"forbidden"|"conflict"|"wrong-epoch"
:from :to :current}`.

**Engine decision (supersedes the GraalJS-first plan).** Steps are validated on the JVM by
`prosemirror-clj` (sibling repo, `:local/root` for now), not by embedded JS. The GraalJS spike
(`experiments/graaljs-spike/`) showed Temurin runs JS in the interpreter 15-60x slower than Node, so
GraalJS would have required switching the JDK. The port was checked against the pinned JS under
random and mutated step workloads (see its README for scope and limits). It is not a proof:
treat any divergence found in production as a port bug and add it to the differential generator.
Measured warm cost is about 1.7 ms per step on a 2000-paragraph document (JS: 0.30 ms).
GraalJS (`pkgs.graalvmPackages.graalvm-ce`) remains the fallback if a divergence cannot be fixed.

Implementation notes that differ from the sketch above:
- `submit!` re-serializes accepted steps through the port, so clients never forward extra keys.
- `attr` and `docAttr` steps naming an attribute the node type does not declare are rejected;
  upstream silently accepts them.
- Rejections other than `stale` and `wrong-epoch` are remembered for idempotent retries too.
- `max-steps`, `max-doc-size` and the request-table bound are options with defaults.

### Delivery (`hpm.collab.delivery`)

Tab state at `(h/tab-cursor [:pm doc-id])`:

```clojure
{:instance "uuid"   ; the editor instance this tab state belongs to
 :epoch    "uuid"
 :ack      40       ; version the instance reported applied
 :boot     {:version 38 :doc {...}}   ; pinned snapshot, cleared once acked past
 :outcomes {"req-id" {...}}}          ; kept until acknowledged
```

Actions are tab-scoped and serialized by Hyper:

- `hello! {instance}` sets `{:instance i :epoch e :ack v :boot {:version v :doc doc}}` with `v`
  as the current version. Pinning the snapshot is what lets a freshly mounted editor start from
  a fixed point while the document keeps moving.
- `submit! {...}` calls the authority and stores the outcome under `:outcomes` for that instance.
  A request from any other instance gets only a stored rejection.
- `ack! {instance epoch version outcome-ids}` only applies when the instance and epoch match and
  `ack ≤ version ≤ current version`. It removes the acknowledged outcomes and clears `:boot`
  once `version ≥ boot.version`.
- `resync! {instance}` works like `hello!`. The client uses it for gaps, epoch changes and log
  truncation.

The feed is a pure function `(feed doc tab) → map`, rendered as **one attribute** inside
`(h/reactive [doc* tab*] ...)`. Edits to a document then re-render only that editor's region,
and only in tabs that have the document open.

```clojure
{:epoch e :instance i
 :boot {:version 38 :doc {...}}      ; present only before ack ≥ boot.version
 :from 40 :to 47                     ; from = ack (or boot version)
 :steps [...] :client-ids [...]      ; count = to − from
 :outcomes {"req-id" {...}}
 :gap true}                          ; from < log-base: steps unavailable → client must resync
```

### Client (`pm-editor`, seamless `defc` plus `pm/editor.js`)

The protocol logic lives in plain JS in the bundle, as pure functions with Node tests. The
`defc` only connects DOM, events and lifecycle. The scanner (`hp.scanner`) is the template: a
mount closure, an `active` flag, and phase events as data.

- **mount**: reuse a stashed session (see hot reload) or make a new `instance = crypto.randomUUID()`.
  Use the instance as the collab `clientID`, then emit `pm-hello`. The editor stays read-only
  until it has a boot.
- **update(feed)**: ignore the feed if `feed.instance ≠ instance`, since it is a render from
  before hello. Then:
  1. No state yet and a boot is present: create `EditorState` from the boot with
     `collab({version})`.
  2. Epoch mismatch or `gap`: go to **recovery**.
  3. Take the part of `steps` from the local version up to `to`, skipping the prefix already
     applied. Apply it with `receiveTransaction`. If `from > local version`, go to recovery.
  4. Settle outcomes (below), then send a debounced `pm-ack` (about 150 ms) with the version
     that was actually applied and the ids of the outcomes that were handled.
  5. Try to send.
- **send**: allow one request in flight. Take `sendableSteps`, freeze it as
  `{request-id, version, steps JSON}` and emit `pm-submit`. If there's no outcome before a
  timeout (Hyper only logs failed actions), resend the *same* request. A rebased batch always
  gets a new id.
- **Outcomes**:
  - `accepted`: the request is done once the local version reaches `to`. The steps arrive in
    the feed and `receiveTransaction` confirms them.
  - `stale`: done. Send again with a new id once the local version reaches `current`.
  - `invalid`, `forbidden`, `conflict` or `wrong-epoch`: stop sending, emit
    `pm-phase {phase "error" code}` and go to recovery.
- **Recovery**: keep the unconfirmed steps, emit `pm-resync`, and rebuild from the new boot.
  Then try to apply the kept steps to the new doc (`step.apply`). Anything that fails is kept as
  a JSON draft and reported through `pm-phase {phase "recovery" ...}`. Nothing is ever dropped
  silently.
- **Hot reload / unmount**: on unmount, stash the
  `{instance, EditorState, in-flight}` in `window.hyper.pmSessions[hostId]`, which survives a
  bundle swap. Remount picks it up without a new hello, keeping undo history and pending edits.
  On real removal with unconfirmed steps, emit `pm-phase {phase "unsaved"}` before destroying.
- **Events**: editor `input`/`keydown` events come out of the shadow root as host events. The
  host must not have `data-on:input`/`data-on:keydown` handlers above the editor. Document this.

## Phases

Each phase starts with red tests that are committed first (AGENTS.md TDD rules). The exit
criteria must pass before the next phase starts.

0. **Spikes.** (a) Run `pm-authority.js` in GraalJS on the devenv JDK and time a 50-step batch,
   or choose the Node sidecar. (b) Check that a typed action on a `defc` inside a fast-updating
   `h/reactive` region is not dropped as `action-not-found` when renders are evicted. (c) Check
   that one bundle loaded through `:require` works under Squint.
   *Exit:* engine chosen, and both risks confirmed or worked around.
1. **Authority** (JVM tests): two submits at the same base give exactly one `accepted` and one
   `stale`; one bad step rejects the batch and leaves the version unchanged; a retry with the
   same id after the document moved on returns the original `accepted`; the same id with a
   different payload returns `conflict`; a wrong epoch is rejected; concurrent submits from
   threads never interleave.
2. **Single editor**: hello, boot and ack, with the editor in the page. Browser check: unrelated
   page re-renders keep focus, selection, IME composition and undo history.
3. **Two-tab collaboration**: submit, outcomes and receive. Tests: delivery `ack!` is monotonic,
   is bounded by the current version, and is tied to the instance; outcomes are kept until
   acked. Browser: two tabs typing at the same time converge, checked by comparing the
   `doc.toJSON()` of both tabs with the authority.
4. **Delivery faults**: client protocol tests in Node for coalesced feeds, repeated feeds, an
   outcome arriving before its steps, a lost outcome followed by a retry, and a stale outcome
   followed by a new id. Browser: a dropped SSE connection reconnects within the grace window
   without resync.
5. **Bootstrap and recovery**: a page reload starts a new instance; hot reload with pending edits
   keeps them; an epoch change or gap recovers unconfirmed steps or reports them.
6. **Durability and compaction**: an append-only log and snapshot for each document, written
   before publishing. Truncate the bounded log to `log-base`, which forces resync for clients
   that fell behind. Bound the request table.
7. **Presence**: a separate atom of `{instance {:user :anchor :head :version :at}}`, updated by a
   throttled `pm-presence` action. Its own `peers` attribute excludes the tab's own instance.
   Positions are mapped through steps the client has seen since `:version`. A `spawn!` sweeper
   expires stale entries. Shown as Decorations and never written into the local selection.

## Open questions

- User identity and authorization: a session cursor from a login, or anonymous names?
- Routing: one document per path param (`/doc/:id`, form-3 view per document)?
- Schema: is basic plus lists enough, and what triggers a schema-version migration?
- Store for phase 6: files under `data/` like hyper-pim, or a database?
- Limits on maximum document size and steps per request.
