# Native authority + Hyper + Vite integration

Tested 2026-11-23 with a named `agent-browser --session hpm-integration --headed`
browser, against a separate JVM on http://localhost:3020. The pre-existing
:3010 development JVM was left alone: the sandbox denied nREPL connections to
:7890, and that process predates the native library dependency. Restart the
normal development processes to run the updated page on :3010/:3011.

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
