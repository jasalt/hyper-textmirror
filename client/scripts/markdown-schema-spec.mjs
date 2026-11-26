import {schema} from 'prosemirror-markdown';
// The native authority uses this model-only view of prosemirror-markdown's
// CommonMark schema. DOM-only keys are omitted, as in schema-spec.mjs.
const keys = ['content','marks','group','inline','atom','defining','isolating','code','inclusive','excludes','attrs'];
const clean = spec => Object.fromEntries(keys.filter(k => k in spec).map(k => [k, spec[k]]));
const nodes = [], marks = [];
schema.spec.nodes.forEach((name, spec) => nodes.push([name, clean(spec)]));
schema.spec.marks.forEach((name, spec) => marks.push([name, clean(spec)]));
console.log(JSON.stringify({nodes, marks}, null, 2));
