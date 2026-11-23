// Regenerate: node client/scripts/text-fixtures.mjs > test/hpm/markdown/changes-fixtures.json
// Differential reference for the JVM's deliberately narrow ChangeSet port.
import {ChangeSet, Text} from '@codemirror/state';
let seed = 12345;
const random = n => { seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0; return seed % n; };
const samples = ['', 'x', '😀', '\n', 'a\nb', 'λ', '**bold**'];
const fixtures = [];
for (let i = 0; i < 80; i++) {
  const text = 'a😀bc\ndefλ' + samples[random(samples.length)];
  const from = random(text.length + 1), to = from + random(text.length - from + 1);
  const specs = [{from, to, insert: samples[random(samples.length)]}];
  if (from > 0) specs.unshift({from: 0, insert: 'prefix'});
  const changes = ChangeSet.of(specs, text.length);
  fixtures.push({text, changes: changes.toJSON(), result: changes.apply(Text.of(text.split('\n'))).toString(),
    positions: Array.from({length: text.length + 1}, (_, pos) => [pos, changes.mapPos(pos, -1), changes.mapPos(pos, 1)])});
}
console.log('[\n' + fixtures.map(f => JSON.stringify(f)).join(',\n') + '\n]');
