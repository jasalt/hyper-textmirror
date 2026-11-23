## Bottom line

**For a HedgeDoc-style Markdown source editor, CodeMirror 6 is a better fit than ProseMirror. Your option 1—Hyper notifications plus explicit collaboration endpoints—can remain the architecture.**

The decisions are largely independent:

- **Editing model:** rich document tree (ProseMirror) versus Markdown text (CodeMirror).
- **Synchronization:** central authority with rebasing versus Yjs CRDT.
- **Transport:** Hyper notification + HTTP pull versus a dedicated WebSocket.

You do **not** need HedgeDoc’s entire frontend architecture to get its editing experience.

I read both local documents, checked `client/src/sync.js`, and inspected HedgeDoc’s `master` and `develop` sources. No project files changed. This is a source-level review, not a runtime test.

## 1. What powers HedgeDoc?

There are two materially different implementations. HedgeDoc’s [README](https://github.com/hedgedoc/hedgedoc#state-of-the-project) identifies `master` as stable 1.x and `develop` as the 2.x rewrite.

| | Your option 1 | HedgeDoc 1.x | HedgeDoc 2 development |
|---|---|---|---|
| Editor | ProseMirror | CodeMirror 5 fork | CodeMirror 6 |
| Shared document | Structured ProseMirror document | Markdown string | Markdown in `Y.Text` |
| Concurrency | Central ordered steps; client rebasing | Text operational transformation (OT) | Yjs CRDT |
| Delivery | Hyper head notification; HTTP submit/pull | Socket.IO operations, acknowledgements, recovery | Custom WebSocket synchronization |
| Browser state | Local editor, pending steps, selection | Local editor, pending operations, selection | Local editor and Yjs replica |
| Rendering Markdown | Separate concern | Markdown-it and extensions | Markdown-it and extensions |

**HedgeDoc is a text editor plus Markdown rendering, not a rich-text editor continually converted into Markdown.** Syntax such as `##`, `**`, and fences remains actual editable text. Preview rendering is separate from collaborative text synchronization.

### HedgeDoc 1.x: closer to your authority model

Its [OT server](https://github.com/hedgedoc/hedgedoc/blob/master/lib/ot/server.js):

1. Receives an operation and base revision.
2. Transforms it against intervening operations.
3. Applies the transformed operation to the server’s string.
4. Appends it to history.

Its [Socket.IO adapter](https://github.com/hedgedoc/hedgedoc/blob/master/lib/ot/editor-socketio-server.js) acknowledges the sender, broadcasts accepted operations, and supports history retrieval.

That is conceptually close to your central authority, but with an important distinction: **HedgeDoc transforms stale submissions on the server; your documented protocol lets the client catch up and rebase before resubmitting.** Neither approach eliminates reconciliation in the browser.

### HedgeDoc 2: a different synchronization model

The [shared realtime document](https://github.com/hedgedoc/hedgedoc/blob/develop/commons/src/y-doc-sync/realtime-doc.ts) holds Markdown in a Yjs text channel and exchanges updates/state vectors.

Its [CodeMirror binding](https://github.com/hedgedoc/hedgedoc/blob/develop/frontend/src/components/editor-page/editor-pane/codemirror-extensions/document-sync/y-text-sync-view-plugin.ts) translates:

- CodeMirror changes → Yjs insert/delete operations;
- Yjs changes → CodeMirror transactions;
- local undo/redo → a Yjs `UndoManager` tracking local origins.

The server still controls access and hosts the shared document. However, this is not your “validate and append each ProseMirror step at one scalar version” model.

**Both HedgeDoc implementations keep interactive editing in the browser. Neither makes keystrokes depend on server-rendered UI updates.**

## 2. How your option 1 compares

Your architectural boundary is sound:

```text
Hyper: document identity, permissions, version notifications, surrounding UI
Editor: immediate typing, selection, composition, undo, pending changes
Endpoints: accepted changes, submission, recovery
```

HedgeDoc uses a dedicated collaboration connection instead of notify-and-pull. That reduces the notification-then-fetch round trip, but does not make concurrency correctness disappear.

Your `client/src/sync.js` already implements the documented separation: bootstrap, serialized HTTP synchronization, retries, and periodic checks.

**I would not switch to WebSockets merely to resemble HedgeDoc.** For modest collaborative use, option 1 is a reasonable KISS trade-off. Change transport if measured latency or traffic warrants it.

Switching to Markdown text simplifies **document semantics and server execution**, not automatically:

- pending-edit reconciliation;
- immutable retries and deduplication;
- reconnect and history-gap recovery;
- cursor positioning.

## 3. Cursor sync: your draft is more explicit about consistency

Your draft correctly treats a position as **a coordinate in a particular document version**. This is especially important when document updates and cursor props travel independently.

A notable source finding: **HedgeDoc 2’s inspected cursor implementation is not simply “Yjs relative positions plus awareness.”** Its [sender](https://github.com/hedgedoc/hedgedoc/blob/develop/frontend/src/components/editor-page/editor-pane/codemirror-extensions/remote-cursors/send-cursor-view-plugin.ts) sends numeric `{from, to}` positions; its server stores/broadcasts them through custom realtime-user messages. That message path does not carry your explicit document-version tag.

I would not copy that simplification into your design. Ordered WebSocket delivery alone does not resolve coordinates across concurrent local edits.

Keep your version-aware approach, with three refinements:

- **Coordinate authority updates and cursor mapping.** Separate cursor storage is fine, but accepting steps and advancing stored cursors must have a consistent ordering.
- **Add a per-instance cursor sequence number.** Latest-value-wins must mean newest *generated* update, not newest arrival. Independent POSTs can arrive out of order.
- **A parked displayed cursor still needs mapping.** When waiting for a future-version cursor’s document changes, continue mapping existing decorations through local/applied transactions.

Also, qualify the draft’s Yjs statement: **awareness distributes ephemeral presence; robust text anchoring normally also needs relative positions and an editor binding.** Awareness alone neither solves positioning nor requires converting the document authority to Yjs.

## 4. Can ProseMirror become a Markdown plaintext editor?

**Yes, but it is usually the wrong abstraction for a new Markdown-source editor.**

Two approaches are possible:

### Parse Markdown into a rich ProseMirror document

This gives Markdown import/export or Markdown-like input shortcuts—not HedgeDoc-style source editing.

It also makes exact source preservation difficult: equivalent Markdown can differ in whitespace, delimiters, list markers, and formatting. Parsing and serializing generally does not preserve all those choices.

### Store literal Markdown in a text-only ProseMirror schema

For example, use a code-block-like text container with preserved newlines.

That lets you reuse your current collaboration stack, but you would be building source-editor behavior—highlighting, indentation, Markdown commands, line handling—on a rich-text foundation.

**Reasonable as a small experiment to preserve your existing investment; not my preferred long-term choice for source editing.**

## 5. Better KISS choices

### A. No simultaneous same-document editing: native `<textarea>`

This is the genuinely small solution:

- browser owns the active input;
- server stores Markdown;
- save with `{base-revision, text}`;
- reject stale saves and preserve the local draft;
- optionally use a fenced document/section editing lease;
- render a sanitized preview through Hyper.

Do not replace an active textarea’s value whenever a reactive render arrives.

This is simple enough to write yourself. It is **not equivalent to HedgeDoc collaboration**.

### B. Simultaneous editing with your central authority: CodeMirror 6 + `@codemirror/collab`

**This is my recommendation if Markdown becomes the primary document format.**

CodeMirror supplies the source-editing experience and Markdown language support. Its [collaboration package](https://codemirror.net/examples/collab/) supplies versioned pending updates and client reconciliation.

Your architecture becomes:

```text
Hyper advertises {doc-id, epoch, version}
                  ↓
CodeMirror adapter pulls accepted text changes
                  ↓
@codemirror/collab reconciles them with local changes

Local edits → POST immutable change batch → server authority
```

Keep the protocol design, but replace ProseMirror steps/tree semantics with text changes.

**Caveat:** CodeMirror’s collaboration package is not a ready-made Clojure server. You still need compatible change decoding/application, validation, history, and recovery. Initially, retaining “reject stale → catch up → retry” avoids implementing server-side rebasing. Text operations are substantially narrower than general ProseMirror transforms, but still deserve tests—especially UTF-16 offsets, multiline changes, and concurrent boundaries.

No React or Next.js is required; CodeMirror can sit inside your existing mount/update/dispose wrapper.

### C. Library-managed CRDT collaboration: CodeMirror 6 + Yjs binding/provider

Choose this if reducing custom synchronization code matters more than retaining your precise JVM authority model.

An established binding such as `y-codemirror.next`, with a suitable provider, gives more collaboration machinery out of the box. It still needs authentication, persistence, lifecycle handling, and operational integration.

Do not reproduce HedgeDoc’s custom binding and transport unless you need its particular behavior.

## Recommendation

| Requirement | Smallest sensible choice |
|---|---|
| Markdown input, no concurrent typing | `<textarea>` + revision-checked saves |
| Better Markdown editing, no concurrent typing | CodeMirror 6 + revision-checked saves |
| Concurrent Markdown, central JVM authority | **CodeMirror 6 + collab + option 1** |
| Concurrent Markdown, established CRDT stack preferred | CodeMirror 6 + Yjs |
| Structured rich-text editing remains important | Keep ProseMirror + option 1 |

**Build the Hyper integration yourself, not the editing engine or concurrency algorithm.** Hyper can remain server-driven around a small browser-owned editor. For HedgeDoc-style authoring, change the document/editor model to text; there is no corresponding need to abandon your notify-and-pull architecture.