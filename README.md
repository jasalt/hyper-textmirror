# hyper-prosemirror

Runnable project skeleton extracted from `../hyper-pim`, using Clojure and
Hyper v0.3.0. ProseMirror dependencies and editor behavior are not implemented yet.
No PIM code, credentials, persisted data, generated files, or Git history is copied.

## Development

Requires Nix and devenv (direnv is optional).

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
devenv shell -- clojure -M:app       # PORT defaults to 3010
devenv shell -- clojure -M:dev:repl  # bare JVM nREPL
```

## Layout

- `src/hpm/web.clj` — minimal page, routes and server lifecycle
- `dev/hpm/dev.clj` — nREPL/app entry point and CSS watcher
- `resources/public/app.css` — starter stylesheet
- `browser-repl/` — Vite proxy and Squint tooling, including the inherited
  Squint #1065 compatibility patch
- `test/` — empty test directory, ready for behavior tests
- `deps.edn`, `devenv.*` — pinned dependencies and development environment

Run future Clojure tests with `devenv tasks run hpm:test` or
`devenv shell -- clojure -X:test`. No PIM-specific tests were carried over.
`devenv test` manages its own processes; stop `devenv up` first.
