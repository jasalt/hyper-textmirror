import { readFileSync } from "node:fs"
import vm from "node:vm"
vm.runInThisContext(readFileSync("dist/pm-authority.js", "utf8"))
const A = globalThis.PMAuthority
const doc = readFileSync("fixtures/doc-2000.json", "utf8")
const one = JSON.stringify([JSON.parse(readFileSync("fixtures/steps-2000.json", "utf8"))[0]])
A.load("k", 0, doc); let v = 0
for (let i = 0; i < 2000; i++) A.applyCached("k", v++, one, 1e7)
const t = performance.now(); for (let i = 0; i < 5000; i++) A.applyCached("k", v++, one, 1e7)
console.log("node applyCached 1 step, cached 2000p doc", ((performance.now() - t) / 5000).toFixed(3), "ms/op")
