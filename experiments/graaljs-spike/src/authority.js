// Headless step authority: no DOM, no state, no collab plugin.
import { Step } from "prosemirror-transform"
import { schema } from "./schema.js"

const cache = new Map() // docId -> {version, node}

export function emptyDoc() {
  return JSON.stringify(schema.topNodeType.createAndFill().toJSON())
}

function apply(doc, steps, maxSize) {
  for (const json of steps) {
    const result = Step.fromJSON(schema, json).apply(doc)
    if (result.failed) return { ok: false, reason: result.failed }
    doc = result.doc
  }
  doc.check()
  if (doc.nodeSize > maxSize) return { ok: false, reason: "too-large" }
  return { ok: true, doc }
}

// Pure: strings in, string out, so the JVM boundary is one String each way.
export function applySteps(docJSON, stepsJSON, maxSize) {
  try {
    const r = apply(schema.nodeFromJSON(JSON.parse(docJSON)), JSON.parse(stepsJSON), maxSize)
    return JSON.stringify(r.ok ? { ok: true, doc: r.doc.toJSON() } : r)
  } catch (e) {
    return JSON.stringify({ ok: false, reason: String(e.message) })
  }
}

// Cached: keeps the parsed Node per document; the JVM passes the version it expects.
// Returns {ok, version} or {ok:false, reason:"cache-miss"} so the JVM can load the doc.
export function load(docId, version, docJSON) {
  cache.set(docId, { version, node: schema.nodeFromJSON(JSON.parse(docJSON)) })
}

export function applyCached(docId, version, stepsJSON, maxSize) {
  const entry = cache.get(docId)
  if (!entry || entry.version !== version) return JSON.stringify({ ok: false, reason: "cache-miss" })
  try {
    const steps = JSON.parse(stepsJSON)
    const r = apply(entry.node, steps, maxSize)
    if (!r.ok) return JSON.stringify(r)
    cache.set(docId, { version: version + steps.length, node: r.doc })
    return JSON.stringify({ ok: true, version: version + steps.length })
  } catch (e) {
    return JSON.stringify({ ok: false, reason: String(e.message) })
  }
}

export function docJSON(docId) {
  return JSON.stringify(cache.get(docId).node.toJSON())
}
