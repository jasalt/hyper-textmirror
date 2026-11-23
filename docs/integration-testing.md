# Native authority + Hyper + Vite integration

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

- True simultaneous browser typing (the protocol's competing-edit rebase is
  covered by Node tests), IME composition, network disconnect/reconnect,
  hot-swapping while requests are in flight, and draft download in the browser.
- Recovery deliberately stops editing with a downloadable draft; it does not
  automatically replay positional edits onto a different document.
- Session stash is page-memory only. A hard reload with unconfirmed edits can
  lose those edits. No persistence or unload protection is implemented.
- Request and document limits exist in the authority, not HTTP body-level
  limits. The demo is anonymous; do not expose it to untrusted users.
- Delivery/feed consistency during concurrent compaction and outcome retention
  under unresponsive clients still need hardening before production use.
