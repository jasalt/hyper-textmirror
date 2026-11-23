# hyper-prosemirror

Collaborative ProseMirror demo using Hyper v0.3.0 and the native Clojure step
validator in `../prosemirror-clj`. Open two tabs: local typing is immediate;
the server validates and orders steps, and Hyper delivers changes over SSE.

This is an in-memory, anonymous demo, not a production service: restarting the
JVM loses the document. There is no authentication, persistence, presence or
multi-document routing. Recovery preserves unsaved edits as downloadable JSON
rather than automatically replaying them at potentially stale positions.

## Development

Requires Nix and devenv (direnv is optional), and a sibling checkout of
`prosemirror-clj` (currently a `:local/root` dependency). `devenv up` installs and
builds the pinned browser bundle before starting the JVM.

```sh
cd hyper-prosemirror
direnv allow                 # optional
devenv up
```

Open **http://localhost:3011** for the app with the Squint browser REPL injected.
The plain Hyper app is at http://localhost:3010.

| Service | Port |
| --- | --- |
| Hyper | 3010 |
| Vite / browser REPL page | 3011 |
| JVM nREPL | 7890 |
| Squint nREPL | 7891 |

These ports and the FlowStorm Xwayland display (`:2`) differ from hyper-pim's.
The development servers bind to all interfaces; use only on a trusted network.
`SOURCE_MAPS=true` is enabled only in the development process.

```sh
brepl -p 7890 "(require 'hpm.web :reload)"
brepl -p 7890 "(hpm.web/start!)"
# Keep the Vite page open for browser evaluation:
brepl -p 7891 "(do (require '[browser :as b]) (b/status))"
```

The JVM REPL includes CIDER, refactor-nrepl and FlowStorm. App startup failures
leave nREPL running for repair. Re-evaluating web functions and editing CSS
refresh connected clients. Restart the app after changing handler options.

Without the development processes:

```sh
cd client && npm ci && npm run build && cd ..
devenv shell -- clojure -M:app       # PORT defaults to 3010
devenv shell -- clojure -M:dev:repl  # bare JVM nREPL
```

## Layout

- `src/hpm/web.clj` — collaborative demo page, collab endpoints and server lifecycle
- `src/hpm/editor.clj` — seamless `defc` wrapper; props are `endpoint` and `head` `{epoch version}`
- `src/hpm/collab/authority.clj` — validated document, step log, idempotency and limits
- `src/hpm/collab/cursors.clj` — ephemeral versioned cursor store, step mapping and expiry
- `src/hpm/collab/http.clj` — `GET /collab/:id`, `GET|POST /collab/:id/steps` (snapshot, catch-up, submit)
- `client/` — pinned npm dependencies, Vite library build, JS schema, session
  (`protocol.js`) and HTTP sync driver (`sync.js`) with Node tests. `npm run build` writes `resources/public/pm/` (gitignored). This is
  separate from the development-only Vite proxy in `browser-repl/`.
- `dev/hpm/dev.clj` — nREPL/app entry point and CSS watcher
- `resources/public/app.css` — starter stylesheet
- `browser-repl/` — Vite proxy and Squint tooling, including the inherited
  Squint #1065 compatibility patch
- `test/` — authority/HTTP/page tests and client/native version/schema parity checks
- `deps.edn`, `devenv.*` — pinned dependencies and development environment

Run all build/test gates with `devenv tasks run hpm:test`, or separately:

```sh
cd client && npm ci && npm test && npm run build && cd ..
devenv shell -- clojure -X:test
```

`devenv test` manages its own processes; stop `devenv up` first.
For JS changes, rebuild the bundle (or run `cd client && npm run watch`) and
reload the page. Hyper component hot swaps retain the editor session in memory.
Do not put `data-on:input` or `data-on:keydown` handlers above the editor: its
native typing events cross the shadow boundary.

Other focused tabs show a colored caret and selection highlight with an anonymous
label. Cursor updates are throttled to 80 ms, travel separately over HTTP, and
are rendered through a replaceable Hyper `cursors` prop. They expire after 30 s
without a heartbeat (swept every 5 s).

Sync model: Hyper re-renders `{epoch version}` into the editor when the
document changes. The editor pulls missing steps and posts its own over plain
HTTP, one request at a time, retrying immutable requests by request-id. A
10 s check, tab visibility and `online` events also pull, so a missed
notification is repaired. Coalesced or dropped renders lose nothing.

See `docs/integration-testing.md` for headed-browser evidence, `docs/collab-plan.md`
for the design and `docs/unimplemented.md` for what is not built or verified.
