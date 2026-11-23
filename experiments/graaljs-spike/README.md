# GraalJS feasibility spike (phase 0a)

Question: can the JVM validate ProseMirror steps by running ProseMirror's own JS in GraalJS?

**Answer: yes on GraalVM CE 25. The default devenv JDK 27 is too slow (interpreter only).**

Date: 2026-11-22. GraalJS / polyglot 25.5.5.0.3, prosemirror-model 1.25.13,
prosemirror-transform 1.12.7, schema basic plus lists.

## Files

| File | Purpose |
|---|---|
| `src/schema.js` | Shared schema (basic plus lists) |
| `src/authority.js` | Headless `applySteps` (stateless) and `load`/`applyCached` (per-document cached `Node`) |
| `dist/pm-authority.js` | The authority bundled as an IIFE by rolldown, 113 KB, no DOM use |
| `src/fixtures.mjs` | Builds fixtures with real `EditorState` transactions: 50 steps (48 typed characters, one bold mark, one heading) on 10- and 2000-paragraph (259 KB) docs, plus invalid batches |
| `src/node-baseline.mjs`, `src/node-onestep.mjs` | The same calls run on Node 24, for comparison |
| `src/spike.clj` | JVM harness: correctness, warm-up, steady state, threading |

## Reproduce

```sh
cd experiments/graaljs-spike
npm install && npx rolldown -c rolldown.config.js && node src/fixtures.mjs
node src/node-baseline.mjs

# Default devenv JDK (27): interpreter only
devenv shell -- bash -c 'cd experiments/graaljs-spike && clojure -M -m spike'

# GraalVM CE 25: optimizing runtime
G=$(nix build --no-link --print-out-paths nixpkgs#graalvmPackages.graalvm-ce)
devenv shell -- bash -c "cd experiments/graaljs-spike && $G/bin/java --enable-native-access=ALL-UNNAMED -cp \"\$(clojure -Spath)\" clojure.main -m spike"
```

## Results

### Correctness: identical on every runtime

- With valid batches, the resulting document is byte-for-byte the same as the one Node and `EditorState` produce.
- Rejected batches:

  | Case | Rejected with |
  |---|---|
  | position out of range | `Position 99999 out of range` |
  | unknown step type | `No step type evil defined` |
  | unknown node type | `Unknown node type: script` |
  | text placed directly in `doc` | `Invalid content for node doc` |
  | heading `level` set to a string | `Expected value of type number…` |
  | link `href` set to a number | `Expected value of type string…` |
  | a valid first step followed by a bad step | whole batch rejected |

  A stale cached version gives `cache-miss`.
- **Gap found: an `attr` step that sets an attribute the node doesn't have is accepted.** The
  test set `level` on a paragraph; the unknown attribute is silently dropped. The document stays
  valid, so this is harmless for the doc, but the step is stored in the log as submitted.
  Clients replaying the log end up with the same document, so this is not a corruption risk.
  Still, the authority should reject it: before applying an `attr` step, check
  `json.attr in nodeAt(pos).type.attrs`. The same check applies to `docAttr`.

### Performance (ms per operation)

| Operation | Node 24 | GraalVM CE 25 (JIT) | JDK 25 / 27 (interpreter) |
|---|---|---|---|
| Context plus bundle eval, first time | – | 980 | 770–960 |
| Another context on a shared `Engine` | – | 61 | 33 |
| 50 steps, 10 paragraphs, stateless | 0.22 | 0.32 | 1.9 |
| 50 steps, 2000 paragraphs, stateless | 3.4 | 4.2 | 51 |
| Parse the 2000-paragraph doc | 0.72 | 1.7 | 14 |
| **1 keystroke step, cached 2000-paragraph doc** | **0.29** | **0.30** | **18** |
| 4 contexts × 50 batches in parallel, 2000 paragraphs | – | 217 total | 2862 total |
| Heap used afterwards | – | 36 MB | 280–520 MB |

JIT warm-up on a fresh context, 50-step batch on the 2000-paragraph doc:
#1 120 ms → #10 19 → #50 8 → #400 5.2 ms.

## Findings

1. **The runtime matters most.** GraalJS only optimizes on a JDK built with JVMCI and the
   Graal compiler that matches its version: GraalVM 25 for polyglot 25.x. On Temurin 27 it
   refuses to optimize ("Java runtime must be ≥ 25 and < 26"). Plain OpenJDK 25 has no Graal
   compiler at all. In both cases it falls back to the interpreter, which is 15–60 times slower.
   On GraalVM CE 25 it matches Node.
2. **Caching the parsed document is necessary for large documents.** A keystroke against a
   cached 259 KB doc takes 0.3 ms. Re-parsing it on every request takes 4.2 ms, and that cost
   grows with document size. This confirms the `load`/`applyCached` design, with the JVM owning
   the version and the cache only being an optimization.
3. **A `Context` belongs to one thread at a time.** Using one context from several threads
   throws `Multi threaded access … not allowed for language(s) js`. Each document (or each
   shard of documents) needs a single-threaded executor that owns its context. This fits the
   per-document lock in the plan: the lock becomes the executor. Contexts on a shared `Engine`
   are cheap (about 30–60 ms) and run in parallel.
4. **Startup cost:** about 1 s for the first context and about 120 ms for the first cold batch.
   Create the engine when the app starts, not on the first request.
5. **JVM flag:** `--enable-native-access=ALL-UNNAMED` silences Truffle's warning about restricted
   methods. Some `sun.misc.Unsafe` deprecation warnings remain on 25 and 27.
6. **Both runtimes run the same bundle.** The JVM and Node used the same `dist/pm-authority.js`
   with identical results. A Node or nbb process stays a drop-in fallback.

## Recommendation

Use **embedded GraalJS, running on GraalVM CE 25**:

- `devenv.nix`: `languages.java.jdk.package = pkgs.graalvmPackages.graalvm-ce;`. This
  replaces Temurin 27. Hyper and the app need Java 21 or later (virtual threads), so 25 works.
- Deployment must use GraalVM 25 too. Pin the polyglot version and the JDK together, because a
  mismatch silently falls back to the interpreter. Fail startup if
  `(.getImplementationName engine)` is `"Interpreted"`, so this can't go unnoticed.
- If staying on Temurin is required, use the Node process (or nbb) with the same bundle.

Follow-ups for phase 1: add the attribute-name check for `attr`/`docAttr` steps; one
executor-owned context per document; create the `Engine` when the app starts.
