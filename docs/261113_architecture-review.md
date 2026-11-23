**The most promising simplification is to use Hyper to announce document changes, rather than to deliver the collaboration protocol itself.** Keep ProseMirror responsible for local editing and rebasing, and keep the server responsible for accepting and ordering changes.

A more radical simplification—if the product permits it—is **server-managed editing leases on blocks**, avoiding concurrent editing of the same text.

I inspected the editor wrapper, client protocol, authority, delivery layer, and design notes. No files changed.

Correction (2026-11-23): when this review was written, `src/hpm/web.clj` had been accidentally replaced in the working tree with the old skeleton page. That change was a mistake and has been reverted. The committed `web.clj` wires the collaborative demo that the README describes: a `pm-editor` inside `h/reactive [document* tab*]`, with hello/submit/ack/resync actions. The review's analysis applies to that integration. Two-tab sync was verified in a headed browser on the committed code; see `integration-testing.md`.

Status (2026-11-23): option 1 is implemented; see `integration-testing.md`.

## What is actually complicated today?

The boundary in `src/hpm/editor.clj` is already small: mount, update, dispose.

Most complexity comes from using reactive component props as a reliable message channel:

- `src/hpm/collab/delivery.clj` maintains per-tab bootstrap snapshots, applied-version acknowledgements, and retained request outcomes.
- `client/src/protocol.js` reconciles those feeds with unconfirmed ProseMirror steps.
- `client/src/editor.js` schedules retries and acknowledgements.

That machinery is justified: **a coalescible render stream is not an ordered operation stream**. The current replayable-feed approach compensates for this correctly in principle, but makes the Hyper boundary much more protocol-heavy.

The useful question is therefore: which responsibilities should stop crossing that boundary?

## 1. Hyper notifications + client-pulled steps — my first choice

Instead of rendering all outstanding steps and outcomes, render only a small descriptor:

```clojure
{:doc-id "..."
 :epoch "..."
 :schema-version 1
 :version 47}
```

The ProseMirror adapter uses ordinary endpoints for collaboration:

```text
Hyper prop update: document is now at version 47
       ↓
GET changes since my confirmed version
       ↓
receiveTransaction(...)

Local editing
       ↓
POST immutable batch with base version + request ID
       ↓
accepted / stale / rejected response
```

Hyper still drives the surrounding UI, permissions display, document selection, and change notifications. The server remains the document authority.

### What becomes simpler

- No per-tab queue of request outcomes rendered into attributes.
- No acknowledgement action just to clear delivered outcomes.
- No pinned bootstrap snapshot retained in tab state: a bootstrap response contains an atomic `{epoch, version, doc}`.
- No coupling between editor submissions and rendered action identities.
- Coalesced notifications are harmless: the newest version is enough to trigger catch-up.

`prosemirror-collab` still does its existing job. The authority’s request deduplication and step log remain useful.

### What does not disappear

You still need immutable retries, epoch handling, log-retention recovery, and careful reconciliation of responses with local state. HTTP responses can be lost too.

The client should serialize catch-up requests, ignore obsolete responses, and recheck the advertised version after each fetch. On reconnect it should reconcile again; a periodic lightweight head check can provide additional protection against missed notifications.

**Trade-off:** an extra fetch after a notification, in exchange for a substantially smaller Hyper-specific protocol.

This is the smallest architectural departure from the current code.

## 2. Hyper shell + dedicated collaboration connection

Keep the same ProseMirror step model, but give it a dedicated WebSocket—or replayable SSE stream plus POST endpoints.

Hyper supplies configuration and renders everything outside the editor. A browser-side collaboration adapter owns the connection.

### Benefits

- Collaboration traffic no longer passes through component rendering.
- Explicit subscription, reconnect, and backpressure behavior.
- A natural place for presence and cursor updates.
- Potentially fewer round trips than notification-and-pull.

### Costs

It introduces another connection lifecycle and its authentication/routing concerns. A socket does **not** eliminate replay, deduplication, or recovery requirements.

**Choose this when** edit frequency, presence, or latency justify a dedicated transport. For the current demo, notification-and-pull is likely the simpler first step.

## 3. Block-level editing leases + versioned saves

This changes the collaboration model rather than merely the transport.

Hyper renders a document as stable-ID blocks. A user acquires a server-issued lease for a block, then edits it locally in ProseMirror. Saves replace that block’s content conditionally:

```text
save(block-id, lease-generation, base-revision, content)
```

Other users can edit different blocks concurrently and see accepted updates through Hyper.

### Why it genuinely simplifies things

Within a leased block, you can remove:

- ProseMirror collaboration rebasing;
- shared positional step history;
- same-block concurrent edit reconciliation.

The server validates submitted content and checks the lease and revision. ProseMirror becomes a local rich-text input rather than a distributed document replica.

### Important constraints

- Lease generations need fencing: an expired owner must not be able to save after ownership changes.
- Block deletion and reordering need explicit server rules.
- Cross-block selections, joins, lists, and undo become more difficult.
- Network loss needs a visible local draft/reacquisition flow.

This works especially well for structured documents, records, cards, annotations, or section-based authoring.

**Choose this when** “people edit different parts together” is sufficient. It is not an equivalent replacement for Google Docs-style simultaneous typing in one paragraph.

## 4. Yjs-backed ProseMirror, with Hyper around it

Use an established ProseMirror/Yjs binding and provider instead of maintaining a custom positional-step collaboration protocol.

This can replace much of the bespoke rebase/reconnect machinery with library-managed synchronization.

However, it changes the authority model:

- The collaborative state becomes CRDT state, not just the server’s accepted ProseMirror step log.
- Server-side semantic validation and rejection of already-locally-applied updates become harder.
- Persistence, schema compatibility, and authorization still need deliberate design.
- Awareness and collaborative undo require their own integration.

**Choose this when** offline editing and mature collaboration tooling matter more than retaining strict “the JVM validates every accepted ProseMirror operation” semantics.

Using Yjs does not require peer-to-peer transport, but a central server transporting CRDT updates is not automatically the same thing as the current validating authority.

## 5. Move step execution to a JavaScript authority

If the painful interface is **Clojure ↔ ProseMirror semantics**, rather than Hyper ↔ browser delivery, a Node authority is another option.

Hyper remains the application server; a document service uses the upstream ProseMirror model and transform packages.

This removes native-port parity work and makes schema/extensions easier to share with the browser. It does **not** simplify the delivery protocol by itself, and adds a process/service boundary.

The GraalJS experiment already explores this general concern. I would treat engine selection as independent of transport selection: notification-and-pull can work with either the native authority or a JS authority.

## Approaches I would avoid

### Replacing the live editor with server-rendered HTML or full snapshots

Fine for read-only views or explicit reloads, but not a general collaboration mechanism. With pending local edits, replacement threatens selection, composition, undo history, and unconfirmed work.

A snapshot says *what the document is*, not how concurrent edits should be reconciled.

### Moving all `EditorState` ownership to the server

Selection, IME composition, plugin state, and responsive typing belong near the browser. Waiting for a server round trip on every edit hurts interaction; adding local prediction recreates reconciliation complexity.

### Assuming server-side rebasing removes client-side rebasing

The browser can accumulate further edits while the server processes a batch. It still needs to reconcile its optimistic state with accepted changes. Server-side rebasing can be useful, but is not a shortcut to a thin client.

## Recommendation

For unrestricted simultaneous rich-text editing:

1. **Keep the native authority and `prosemirror-collab` initially.**
2. **Reduce Hyper’s editor props to identity, epoch, version, and configuration.**
3. **Move bootstrap, catch-up, and submission to explicit endpoints.**
4. Keep `EditorView`, selection, undo, and pending steps entirely browser-owned.

For a more structured product, evaluate **block leases before investing further in fine-grained collaboration**. That is the option that removes concurrency complexity rather than relocating it.

In short: **let Hyper drive the application and advertise accepted state; let a small ProseMirror adapter synchronize the editor.**