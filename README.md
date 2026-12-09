# hyper-prosemirror

Four independent collaborative editor demos in one Hyper v0.3.0 application:

- `/` — links to all three editors.
- `/prosemirror` — rich text, validated by native Clojure in `../prosemirror-clj`.
  - <img width="2469" height="530" alt="Screenshot_20261209_093500" src="https://github.com/user-attachments/assets/5a8dc9e2-6a63-406e-a843-7301327fc00c" />
- `/markdown` — CodeMirror 6 source editing, with a JVM-rendered Markdown preview.
- `/prosemirror-markdown` — rich text in `prosemirror-markdown`'s CommonMark schema,
  with accepted nodes serialized back to raw Markdown on the JVM.
- `/markdown-richtext` — editable Markdown on the left and editable ProseMirror
  rich text on the right, sharing one collaborative Markdown document. Each pane
  retains its own selection. Rich-text edits normalize Markdown formatting; use
  CommonMark content (unsupported Markdown extensions can be lost on rich edits).
  Source-pane remote cursors use Markdown offsets; rich-pane remote cursors are
  not displayed. Both panes support file drops.

[Screencast_20261209_092219.webm](https://github.com/user-attachments/assets/e298ed24-8f7c-412d-bfd4-32c8d1f0fa6a)


Open either editor in two tabs: typing is local and immediate; the server orders
and validates updates. Hyper announces versions over SSE; editors pull changes
and submit batches over HTTP. All editors show remote carets and selections.
The four demos have separate documents. Only the two panes within
`/markdown-richtext` edit the same document.

This is an in-memory, anonymous demo, not a production service: restarting the
JVM loses all documents. There is no authentication or document persistence. Recovery
preserves unsaved edits as downloadable JSON (PM) or Markdown (CM), rather than
replaying them at potentially stale positions.

### File drops

Drop files onto any editor to upload them (maximum 10 MiB per file). PNG, JPEG,
GIF, and WebP are inserted as images; other files become download links.
CodeMirror shows Markdown references and its accepted preview renders images.
ProseMirror Markdown shows images in the editor and references in its raw Markdown
preview. Pending drop positions track collaborative edits; failed uploads show an
error without inserting a broken reference.

`POST /uploads` accepts raw bytes with `Content-Type: application/octet-stream`
and `X-File-Upload: 1`, returning `{url, image}`. `GET /uploads/<id>` serves the
file. Files are saved under generated names in ignored `data/uploads/` and survive
restarts, independently of the in-memory documents. Non-image files are forced
to download. Uploads are anonymous, with no quotas or automatic orphan cleanup;
this endpoint is for the demo, not untrusted public hosting.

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

- `src/hpm/web.clj` — landing/editor routes, independent demo state and server lifecycle
- `src/hpm/markdown/` — text authority, ChangeSet application/mapping, Hyper CodeMirror
  wrapper and safe Nextjournal Markdown Hiccup rendering
- `src/hpm/prosemirror_markdown/` — CommonMark-schema ProseMirror wrapper and
  native accepted-node Markdown serialization
- `src/hpm/editor.clj` — seamless `defc` wrapper; props are `endpoint` and `head` `{epoch version}`
- `src/hpm/collab/authority.clj` — validated document, step log, idempotency and limits
- `src/hpm/collab/cursors.clj` — shared ephemeral cursor lifecycle with pluggable PM/text mapping
- `src/hpm/collab/http.clj` — shared bounded JSON transport, with default PM operations:
  `GET /collab/demo`, `GET|POST /collab/demo/steps`. Markdown uses
  `GET /collab/markdown/demo`, `GET|POST /collab/markdown/demo/updates`.
  ProseMirror Markdown uses `GET /collab/prosemirror-markdown/demo` and
  `GET|POST /collab/prosemirror-markdown/demo/steps`.
  Each endpoint also accepts `POST .../cursors`.
- `client/` — pinned npm dependencies, Vite library build, JS schemas, session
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

## Markdown preview and collaboration

CodeMirror uses `@codemirror/collab`; the JVM applies its ChangeSet JSON using
UTF-16 positions and LF newlines. Stale submissions catch up and rebase in the
browser. Server versions count updates, not HTTP requests. An 80-case generated
fixture suite compares JVM text application and position mapping against the
pinned CodeMirror implementation. Regenerate it with:

```sh
node client/scripts/text-fixtures.mjs > test/hpm/markdown/changes-fixtures.json
```

`nextjournal/markdown` renders accepted text to Hiccup on the JVM. A separate Hyper
region owns preview DOM; cursor updates do not reparse Markdown. Parsing is lazy
and shared per accepted version, outside submission. The preview can lag local
pending edits and stays at the last accepted state while offline. Raw HTML is
shown as text; unsafe link/image schemes are refused. No browser Markdown parser
or rich-text/source conversion is involved.

All browser sessions use `client/src/sync.js` and the latest-value cursor sender
in `client/src/shared/`; model reconciliation and decorations remain editor-specific.
The cursor store advances positions through accepted changes and maps outgoing
selections back through pending local changes, just as on the PM side.

See `docs/integration-testing.md` and `docs/combined-editor-testing.md` for browser
evidence, and `docs/collab-plan.md` for the original design.
