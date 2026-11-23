# Native authority + Hyper + Vite integration

## 2026-11-23: remote cursors

- JVM: 31 tests / 133 assertions; Node: 23 tests. Vite build succeeds (278 kB).
- Reused the headed `hpm-integration` browser on :3020. Real typing in a second
  tab produced one caret and an `Anonymous` label in the first. Selecting
  positions 2–6 highlighted exactly `urso` in `CursorEdit together.`.
- Two separate windows: selected `Curs` remotely, then inserted `AAA` before
  it in the receiver. The highlight remained on `Curs`, with server positions
  advanced from 3–7 to 6–10 at version 8.
- Closing the remote window removed its caret within the next check (1 s).
- Screenshot inspected: colored caret, label and translucent inline selection
  were visible in the shadow-root editor. IME remains unverified.

## 2026-11-23: notify-and-pull (architecture review option 1)

Replaced the replayable-feed protocol. `hpm.collab.delivery`, the tab-cursor
delivery state and the `pm-hello`/`pm-submit`/`pm-ack`/`pm-resync` actions are
gone. The page renders `<pm-editor endpoint="/collab/demo" head="{epoch,version}">`;
`hpm.collab.http` serves the snapshot, `steps?since=` and the submit POST
(JSON content type, same-origin `Origin`, 2 MiB body limit, user from server).
`client/src/sync.js` serializes calls, backs off on failure and polls every 10 s.

Gates: JVM 28 tests / 111 assertions; Node 18 tests (session + sync driver
against a fake server: lost response retried idempotently, missed notification
repaired by poll, backoff, serialization, concurrent rebase). Bundle 274 kB.

Headed browser on :3020 (`hpm-integration` session, current tree):
- Two tabs, real keyboard typing, alternating three rounds each way: every edit
  appeared in the other tab within 1 s, zero pending, no Unrelated render clicks.
- Two windows each dispatching 40 inserts at 20 ms concurrently: both reached
  version 172 with identical document JSON, 80 of each character, zero pending.
- Unrelated render while focused, with a local edit: same element and
  EditorView, focus kept, edit saved.
- Missed notification simulated by disabling `behind` in one window: the edit
  was absent after 2 s and present after the 10 s poll.
- Reload booted at the current version; later remote typing arrived. Server log:
  no errors and no `action-not-found`.

Earlier sections below describe the replaced feed protocol and are kept as
history; their action/ack details no longer apply.

Tested 2026-11-23 with a named `agent-browser --session hpm-integration --headed`
browser, against a separate JVM on http://localhost:3020. The pre-existing
:3010 development JVM was left alone: the sandbox denied nREPL connections to
:7890, and that process predates the native library dependency. Restart the
normal development processes to run the updated page on :3010/:3011.

## Correction: cross-tab watch collision

The initial cross-tab check was insufficient: interacting with the older tab
could trigger a full render and mask a missing document watch. A user reported
that new-tab edits only appeared in older tabs after clicking Unrelated render.
Hyper v0.3.0 keys subview watches by region ID and dependency identity, omitting
the tab ID. Our explicit `document-region` ID therefore let each new tab replace
the preceding tab's shared-document watch.

Removed that explicit ID so Hyper generates a stable tab-scoped region ID.
A regression test renders two real home pages, installs their watches, checks
both receive document notifications, then tears down the newer tab and checks
the older tab still receives notifications. It failed all three assertions
before the fix; the JVM suite now passes 30 tests / 113 assertions.

Headed-browser recheck on :3021: new-tab typing appeared in the untouched older
tab at version 14; reverse-direction edits appeared at version 29. Opened a
third tab, typed, closed it, then typed in the second tab: the oldest tab reached
version 47 with all edits and zero pending steps. Both older tabs kept Count: 0
throughout; no Unrelated render clicks were used. The existing headed
`hpm-integration` session was reused because launching another headed browser
failed in the Wayland environment.

## Automated gates

- JVM: 29 tests, 110 assertions, no failures/errors (authority, delivery,
  `PORTED.edn` vs client package pins, JS vs native model-relevant schema spec).
- Node: six protocol tests pass: immutable retry requests, outcomes before
  steps, repeated/coalesced feeds, two-client rebasing, wrong-instance/gap
  handling and draft-preserving recovery.
- Vite build succeeds, producing a single ES module and ProseMirror CSS in
  `resources/public/pm/`. npm reports one deduplicated copy of model/state/
  transform across dependencies. The JVM does not load JavaScript.

## Headed browser checks

- Loaded the ES module through `defc :require` compiled by Squint; boot and
  acknowledgement completed. The editor is inside an open shadow root.
- Focused the actual editor, typed with `agent-browser keyboard type`:
  `Native Clojure!` was accepted, reached version 15 and had zero pending steps.
- Opened a second tab at the same URL: it booted with identical text/version.
- Typed in the second tab and used undo in the first. Remote edits and the undo
  propagated. Both tabs then edited in turn and converged to identical JSON at
  version 50, with zero pending steps.
- Triggered an unrelated render while the editor had focus: the EditorView
  identity, selection and focus were unchanged. Repeated this with 40 renders
  at 40 ms intervals; identity, selection and focus still matched. Typing after
  the burst was accepted (version 64, zero pending). No action-not-found or
  browser errors were recorded in this run.
- Sent an `evil` step through the host's actual pm-submit event. Temporarily
  blocked the ack to inspect the returned feed: status `invalid`, reason
  `No step type evil defined (step 0)`, document still at version 50.
- Reloaded the page: the new editor instance booted the server's current
  document with zero pending steps.

The CLI snapshot did not expose the shadow-root textbox, so focus was set via
`agent-browser eval` on `host.pmView.focus()`; typing/undo used real keyboard
commands. Diagnostics use `host.pmView` and `host.pmSession`.

## Not yet verified / limitations

The current, maintained list is `unimplemented.md`. The notes below are from the
earlier runs.

- True simultaneous browser typing (the protocol's competing-edit rebase is
  covered by Node tests), IME composition, network disconnect/reconnect,
  hot-swapping while requests are in flight, and draft download in the browser.
- Recovery deliberately stops editing with a downloadable draft; it does not
  automatically replay positional edits onto a different document.
- Session stash is page-memory only. A hard reload with unconfirmed edits can
  lose those edits. No persistence or unload protection is implemented.
- The demo is anonymous with no authorization on `/collab/:id`; do not expose
  it to untrusted users. Origin checking is not a substitute for auth/CSRF tokens.
- The authority remembers the last 1000 request outcomes. A retry after its
  outcome is evicted is still safe (accepted earlier → `stale`, then its own
  steps are pulled and confirmed by client id), but this is untested.
  Compaction policy is not wired up.
- Every notified tab pulls after each change (N tabs → N GETs per batch).
  Fine for a demo; batch or push steps for many viewers.
