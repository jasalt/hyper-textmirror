// Same bundle and same calls as the JVM spike, run on Node for comparison.
import { readFileSync } from "node:fs"
import vm from "node:vm"
vm.runInThisContext(readFileSync("dist/pm-authority.js", "utf8"))
const A = globalThis.PMAuthority
const read = (f) => readFileSync(`fixtures/${f}`, "utf8")
const time = (label, n, f) => {
  for (let i = 0; i < n; i++) f()          // warm-up
  const t = performance.now(); for (let i = 0; i < n; i++) f()
  console.log(label.padEnd(40), ((performance.now() - t) / n).toFixed(3), "ms/op")
}
for (const n of [10, 2000]) {
  const doc = read(`doc-${n}.json`), steps = read(`steps-${n}.json`)
  const r = JSON.parse(A.applySteps(doc, steps, 1e7))
  console.log(`doc-${n} matches expected:`, JSON.stringify(r.doc) === read(`result-${n}.json`))
  time(`applySteps (parse each time) ${n}p`, n === 10 ? 2000 : 100, () => A.applySteps(doc, steps, 1e7))
  time(`applyCached ${n}p`, n === 10 ? 2000 : 500, () => { A.load("d", 0, doc); }) // load cost
  A.load("d", 0, doc)
  time(`  load only ${n}p`, n === 10 ? 2000 : 100, () => A.load("d", 0, doc))
  let v = 0; A.load("c", 0, doc)
  time(`applyCached steady ${n}p`, n === 10 ? 2000 : 500, () => { A.load("c", 0, doc) ; JSON.parse(A.applyCached("c", 0, steps, 1e7)) })
}
const bad = JSON.parse(read("bad.json"))
for (const [k, steps] of Object.entries(bad)) console.log("bad", k.padEnd(20), A.applySteps(read("doc-10.json"), JSON.stringify(steps), 1e7))
