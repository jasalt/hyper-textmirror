# Collaborative ProseMirror on Hyper: plan

Status: native authority, notify-and-pull sync over `/collab` HTTP endpoints, seamless
editor and the Vite client bundle are implemented (architecture review option 1, commit
`ab0fd3d`; it replaced the earlier replayable-feed/ack protocol). Headed-browser checks
cover two tabs, concurrent edits, missed notifications, unrelated renders and reload; see
`integration-testing.md`. What is not built is listed in `unimplemented.md`. Targets Hyper
v0.3.0 (`e3ebe1a`), prosemirror-state 1.4.4, -view 1.43.0, -model 1.25.13, -transform 1.12.7,
-collab 1.3.1.

## Principles

- **The server owns accepted changes, and the browser owns typing.** Local transactions apply
  straight away. The server decides the order of steps, validates them, and publishes them.
- **Each piece of state has one owner:**

  | State | Owner | Lives in |
  |---|---|---|
  | Document, version, step log, request outcomes | Document authority | per-document atom (`hpm.collab.authority`) |
  | EditorState, confirmed version, unconfirmed steps, in-flight request, selection, undo | Browser | `pm-editor` session (`client/src/protocol.js`) |
  | Remote selections | Presence | separate cursor atom (`hpm.collab.cursors`), mapped to head; see `261123_cursor-sync-draft.md` |

  Hyper tab state holds nothing for collaboration.
- **Hyper announces, HTTP delivers.** Renders carry only `{epoch version}`. A notification that
  is coalesced, dropped or stale costs nothing: the client compares it with its own version and
  pulls what it is missing. Steps and outcomes never pass through rendering or Hyper actions. Ephemeral cursors
  are a separate `cursors` prop, published over `POST /collab/:id/cursors`.
- **Requests are immutable and idempotent.** A batch keeps its `request-id` until it has an
  outcome; the authority returns the stored outcome for a retry. The client never treats "the
  version changed" as "my request finished": it waits for the outcome, then for its steps.
- **Missed notifications self-heal.** The client also pulls on a 10 s timer, when the tab becomes
  visible and on `online`.

## Architecture

```
browser tab                                        JVM (Hyper + Ring)
┌──────────── pm-editor (defc, seamless) ──────┐
│ head attr {epoch version} ◀── h/reactive [document*] ◀── authority/head
│                                              │
│ sync.js (one call at a time, backoff, poll)  │  GET  /collab/:id               ─▶ authority/snapshot
│ Session + EditorView + collab plugin         │  GET  /collab/:id/steps?since=v ─▶ authority/steps-since
│                                              │  POST /collab/:id/steps         ─▶ authority/submit!
└──────────────────────────────────────────────┘     (hpm.collab.http, Hyper :middleware)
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

### HTTP endpoints (`hpm.collab.http`)

`wrap-collab` is installed through Hyper's `:middleware`, with
`{:document (fn [id] doc-atom-or-nil) :user (fn [req] user)}`. Every response is JSON with
`Cache-Control: no-store` and is read from one authority state, so it is atomic.

| Request | Response |
|---|---|
| `GET /collab/:id` | `{epoch schema-version version doc log-base}` |
| `GET /collab/:id/steps?since=v` | `{epoch from to steps client-ids}`, plus `gap: "future"\|"truncated"` |
| `POST /collab/:id/steps` | the authority outcome for `{request-id instance epoch version steps}` |

Refused: unknown document 404, other methods 405, non-integer `since` 400, a POST whose
`Origin` differs from `Host` 403, non-JSON content type 415, a body that is not a JSON object
400, a body over 2 MiB 413. The user is taken from `:user`, never from the body. The demo
uses `"anonymous"` and has no authorization.

### Page (`hpm.web`)

```clojure
(h/reactive [document*]
  [:section (pm-editor {:id "demo-editor" :endpoint "/collab/demo"
                        :head (authority/head document*)})])
```

Do not set an explicit `:id` on the reactive region: in Hyper v0.3.0 the watch key omits the tab
id, so a shared region id lets each new tab replace the older tab's document watch.

### Client (`pm-editor`, `client/src/{protocol,sync,editor}.js`)

The `defc` only passes `endpoint` and `head` to `pm/mount` and forwards `update(head)`.

- **Session** (`protocol.js`, DOM- and network-free, Node tests):
  - `boot({epoch version doc})` creates `EditorState` with `collab({version, clientID: instance})`.
  - `behind(head)` records the server version; an epoch change goes to recovery.
  - `receive(range)` applies pulled steps with `receiveTransaction`, skipping a prefix already
    applied. A range that starts past the local version, is malformed, has a gap or another
    epoch goes to recovery.
  - `request()` returns the in-flight request again, or freezes a new one from
    `sendableSteps` once the session has caught up with the known server version.
  - `outcome(out)` settles only the in-flight request: `accepted`/`stale` clear it (its steps,
    or the ones that made it stale, are then pulled); anything else goes to recovery.
- **Sync driver** (`sync.js`): loops boot → pull → submit → (poll probe) one HTTP call at a
  time. Network or HTTP errors back off from 0.5 s to 15 s and resend the same request.
  After the loop goes idle it schedules a 10 s probe pull.
- **Editor** (`editor.js`): creates the `EditorView` once, kicks the driver on local doc
  changes, re-renders status and editability, adds `visibilitychange`/`online` checks.
  Diagnostics: `host.pmView`, `host.pmSession`.
- **Recovery**: the editor becomes read-only. Unconfirmed steps and the local document are
  kept as a JSON draft with a download button; the session reboots from a fresh snapshot.
  Kept steps are **not** replayed onto the new document.
- **Remount**: on unmount the session is kept in a module-level `Map` keyed by host id and
  endpoint, and reused on remount, keeping undo history and pending edits across morphs.
- **Events**: editor `input`/`keydown` events come out of the shadow root as host events. The
  host must not have `data-on:input`/`data-on:keydown` handlers above the editor.

## Phases

Each phase starts with red tests that are committed first (AGENTS.md TDD rules). The exit
criteria must pass before the next phase starts.

Status: phases 0–3 are done; 4 and 5 are partly done under the notify-and-pull design (Node
tests cover lost responses, missed notifications, coalesced and overlapping pulls; browser
reconnect and hot-swap checks are not done). 6 is not started; 7 has a working cursor implementation (see the cursor draft's status). The phase texts below
are the original plan and still mention delivery acks and feeds, which no longer exist;
`unimplemented.md` tracks what remains.

0. **Spikes.** (a) Run `pm-authority.js` in GraalJS on the devenv JDK and time a 50-step batch,
   or choose the Node sidecar. (b) Check that a typed action on a `defc` inside a fast-updating
   `h/reactive` region is not dropped as `action-not-found` when renders are evicted. (c) Check
   that one bundle loaded through `:require` works under Squint.
   *Exit:* engine chosen, and both risks confirmed or worked around. the two test gaps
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
