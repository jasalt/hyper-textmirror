// Generates realistic step batches with real EditorState transactions.
import { writeFileSync, mkdirSync } from "node:fs"
import { EditorState, TextSelection } from "prosemirror-state"
import { schema } from "./schema.js"

const para = (i) => schema.nodes.paragraph.create(null, schema.text(`Paragraph ${i} lorem ipsum dolor sit amet, consectetur adipiscing elit.`))
const docOf = (n) => schema.nodes.doc.create(null, Array.from({ length: n }, (_, i) => para(i)))

// 50 single-character typing steps at the end of paragraph 0, plus bold + heading.
function typingBatch(doc) {
  let state = EditorState.create({ doc, selection: TextSelection.create(doc, 1 + para(0).content.size) })
  const steps = []
  for (const ch of "Hello, collaborative world typed one key at a time!".slice(0, 48)) {
    const tr = state.tr.insertText(ch)
    steps.push(...tr.steps); state = state.apply(tr)
  }
  let tr = state.tr.addMark(1, 6, schema.marks.strong.create())
  steps.push(...tr.steps); state = state.apply(tr)
  tr = state.tr.setBlockType(1, 1, schema.nodes.heading, { level: 2 })
  steps.push(...tr.steps); state = state.apply(tr)
  return { steps: steps.map(s => s.toJSON()), result: state.doc.toJSON() }
}

mkdirSync("fixtures", { recursive: true })
for (const n of [10, 2000]) {
  const doc = docOf(n)
  const { steps, result } = typingBatch(doc)
  writeFileSync(`fixtures/doc-${n}.json`, JSON.stringify(doc.toJSON()))
  writeFileSync(`fixtures/steps-${n}.json`, JSON.stringify(steps))
  writeFileSync(`fixtures/result-${n}.json`, JSON.stringify(result))
  console.log(n, "paragraphs:", steps.length, "steps, doc", JSON.stringify(doc.toJSON()).length, "bytes")
}

// Invalid inputs, all against doc-10.
const bad = {
  "out-of-range": [{ stepType: "replace", from: 99999, to: 99999, slice: { content: [{ type: "text", text: "x" }] } }],
  "unknown-step": [{ stepType: "evil", from: 1 }],
  "unknown-node": [{ stepType: "replace", from: 1, to: 1, slice: { content: [{ type: "script", text: "x" }] } }],
  "bad-attr": [{ stepType: "attr", pos: 0, attr: "level", value: "x" }],     // pos 0 = paragraph: no such attr
  "bad-heading-level": null,                                                  // filled below
  "schema-violation": [{ stepType: "replace", from: 0, to: 0, slice: { content: [{ type: "text", text: "loose text at doc level" }] } }],
  "bad-mark-attr": [{ stepType: "addMark", from: 1, to: 5, mark: { type: "link", attrs: { href: 42 } } }],
}
{
  const doc = docOf(10)
  const state = EditorState.create({ doc })
  const tr = state.tr.setBlockType(1, 1, schema.nodes.heading, { level: 2 })
  const s = state.apply(tr)
  const attr = { stepType: "attr", pos: 0, attr: "level", value: "not-a-number" }
  bad["bad-heading-level"] = [...tr.steps.map(x => x.toJSON()), attr]
}
// Second half of a batch fails: whole batch must be rejected.
bad["partial-batch"] = [JSON.parse(JSON.stringify(typingBatch(docOf(10)).steps[0])), bad["out-of-range"][0]]
writeFileSync("fixtures/bad.json", JSON.stringify(bad))
