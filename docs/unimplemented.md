# Unimplemented and unverified

What hyper-prosemirror does **not** do yet, as of 2026-11-23 (commit `ab0fd3d`, notify-and-pull
sync, with remote cursors added afterwards). "Unverified" means the code path exists but has no test or browser evidence. Design
background: `collab-plan.md`, `261113_architecture-review.md`, `261123_cursor-sync-draft.md`.
Evidence for what works: `integration-testing.md`.

## Security and multi-user (blocks any non-trusted deployment)

- **No authentication or authorization.** `/collab/:id` serves and accepts edits from anyone
  who can reach the server; the user is the constant `"anonymous"`. The authority supports an
  `:authorize` function, but nothing passes one.
- **No CSRF token.** POSTs are refused when `Origin` differs from `Host` and require a JSON
  content type; requests without `Origin` are accepted. Behind a proxy that rewrites `Host`,
  the origin check may reject legitimate posts. There is no configurable allow-list.
- **No rate limiting** of submits, pulls or snapshot fetches per session or IP.
- Development servers bind to all interfaces (README).

## Documents and routing

- **One hard-coded document** (`demo`) in a `defonce` atom. No `/doc/:id` routes, no document
  creation, listing or deletion.
- Snapshot responses send the whole document every time; no ETag or conditional GET.

## Durability

- **No persistence.** The document, step log and request table live in memory and are lost on
  restart. Phase 6 (append-only log + snapshot written before publishing) is not started.
- **No compaction policy.** `authority/compact!` exists and clients handle `gap: "truncated"`
  by rebooting, but nothing calls it, so the step log grows without bound.
- **Epoch changes** (restore, reset) have no trigger; client handling is tested in Node only.

## Client robustness

- **Local unsent work is page-memory only.** A reload, tab close or crash with pending steps
  loses them. No `beforeunload` warning, no `localStorage`/IndexedDB stash.
- **Recovery does not replay.** After a gap, epoch change or rejected batch, unsent steps are
  kept as a downloadable JSON draft; they are not re-applied to the new document, and there is
  no UI to merge the draft back.
- **Draft download** has not been exercised in a browser.
- **Retry after outcome eviction is untested.** The authority keeps the last 1000 outcomes. A
  request retried after its outcome was evicted is reprocessed: if it had been accepted, its
  version no longer matches, so it gets `stale`, and the client then pulls its own steps. That
  reasoning has no test.
- **Network disconnect/reconnect** of either the Hyper SSE stream or the HTTP endpoints has not
  been tested in a browser (Node tests cover failed fetches and backoff only). The `online`
  and `visibilitychange` checks are unverified.
- **Hot swap** of the bundle or component with a request in flight is unverified. The session
  survives remounts through a module-level `Map`; a new bundle has a new `Map`, so a real bundle
  hot swap starts a fresh session.
- **IME composition** while remote steps arrive is unverified.
- **Undo across remote changes** was checked manually once under the old protocol only.
- Errors are logged to the console and shown as "offline, retrying"; there is no distinction
  between network errors and 4xx responses (a 4xx is retried with backoff indefinitely).

## Scalability

- **N tabs → N pulls per change.** Every notified tab issues `GET /steps` after each accepted
  batch, and every tab polls every 10 s. Fine for a demo, not for many viewers.
- Each step costs about 1.7 ms to validate natively on a 2000-paragraph document; there is no
  load test of the HTTP path.
- One JVM holds the document; no multi-node coordination.

## Features

- **Remote cursors** are built; see `261123_cursor-sync-draft.md`. Remaining:
  authenticated names, label fade, per-instance rate limiting, IME verification,
  and an authoritative disconnect hook. Closing sends a best-effort removal;
  after a crash the cursor expires in 30–35 s. Colours can collide.
- Presence shares the editor's reactive region with the head notification (but
  not document steps). No scale test of cursor-driven renders is done.
- **Editing UI**: no toolbar or menu, no input rules, no list commands (`wrapInList`,
  `splitListItem`) even though the schema has list nodes. Only base keymap, undo/redo and
  bold/italic shortcuts.
- Schema is fixed (basic + lists); no schema-version migration path.
- No comments, track changes or version history UI.

## Port (`../prosemirror-clj`)

- No DOM parser/serializer, `Transform` builder, structure helpers, drop point or resolve cache:
  the authority only replays client steps.
- Differential testing gives confidence, not proof; divergences found later must be added to the
  generator. GraalJS remains the documented fallback.

## Tooling and docs

- The development JVM's nREPL on :7890 was not reachable from the agent sandbox, so live reload
  was not used during this work; processes were restarted instead.
- Vite warns that `inlineDynamicImports` is deprecated (`codeSplitting: false` is suggested).
- `collab-plan.md` phase texts still describe the original ack/feed protocol; its status
  sections point here.
- `integration-testing.md` keeps the earlier feed-protocol evidence as history.
