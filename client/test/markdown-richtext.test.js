import {test} from 'node:test';
import assert from 'node:assert/strict';
import {EditorState, TextSelection} from 'prosemirror-state';
import {defaultMarkdownParser as parser, defaultMarkdownSerializer as serializer} from 'prosemirror-markdown';
import {textChange, updateRichDocument} from '../src/markdown-richtext/changes.js';

test('minimal Markdown changes reconstruct the target', () => {
  for (const [before, after] of [['abc', 'abXc'], ['abc', 'ac'], ['', '# Title'], ['same', 'same'], ['🌍!', '🌎!']]) {
    const c = textChange(before, after);
    assert.equal(before.slice(0, c.from) + c.insert + before.slice(c.to), after);
  }
});

test('source edits update the rich document while mapping its independent cursor', () => {
  let state = EditorState.create({doc: parser.parse('hello world')});
  state = state.apply(state.tr.setSelection(TextSelection.create(state.doc, 7)));
  const doc = parser.parse('hello brave world');
  state = state.apply(updateRichDocument(state, doc));
  assert.ok(state.doc.eq(doc));
  assert.equal(state.selection.head, 13);
  assert.equal(updateRichDocument(state, doc), null);
});

test('structural source edits and rich edits round-trip through Markdown', () => {
  const texts = ['hello', '# hello', '* one\n* two', '> quote\n\n```js\nx()\n```', '', '![x](/uploads/x.png)', '**bold** and *em*'];
  for (const before of texts) for (const after of texts) {
    const state = EditorState.create({doc: parser.parse(before)});
    const doc = parser.parse(after);
    const tr = updateRichDocument(state, doc);
    assert.ok((tr ? state.apply(tr).doc : state.doc).eq(doc), `${before} -> ${after}`);
    assert.ok(parser.parse(serializer.serialize(doc)).eq(doc));
  }
});
