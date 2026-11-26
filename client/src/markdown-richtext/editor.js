import {mount as mountMarkdown} from '../markdown/editor.js';
import {EditorView} from 'prosemirror-view';
import {EditorState} from 'prosemirror-state';
import {textChange, updateRichDocument} from './changes.js';
import {schema, defaultMarkdownParser, defaultMarkdownSerializer} from 'prosemirror-markdown';
import {keymap} from 'prosemirror-keymap';
import {baseKeymap, toggleMark} from 'prosemirror-commands';
import {history, undo, redo} from 'prosemirror-history';
import {splitListItem, liftListItem, sinkListItem} from 'prosemirror-schema-list';
import {inputRules, wrappingInputRule, textblockTypeInputRule} from 'prosemirror-inputrules';
import {Fragment, Slice} from 'prosemirror-model';
import {fileDrops} from '../uploads.js';
import 'prosemirror-view/style/prosemirror.css';

export function mount(root, host, endpoint, head, cursors) {
  let rich, source, session, drops, lastText, updating = false;
  const plugins = [history(), inputRules({rules: [
    wrappingInputRule(/^\s*>\s$/, schema.nodes.blockquote),
    wrappingInputRule(/^\s*([-+*])\s$/, schema.nodes.bullet_list),
    wrappingInputRule(/^(\d+)\.\s$/, schema.nodes.ordered_list, m => ({order: +m[1]})),
    textblockTypeInputRule(/^(#{1,6})\s$/, schema.nodes.heading, m => ({level: m[1].length})),
    textblockTypeInputRule(/^```$/, schema.nodes.code_block),
  ]}), keymap({'Mod-z': undo, 'Mod-y': redo, 'Shift-Mod-z': redo,
    'Mod-b': toggleMark(schema.marks.strong), 'Mod-i': toggleMark(schema.marks.em),
    Enter: splitListItem(schema.nodes.list_item),
    'Mod-[': liftListItem(schema.nodes.list_item), 'Mod-]': sinkListItem(schema.nodes.list_item)}), keymap(baseKeymap)];
  function transaction(tr) {
    drops?.map(pos => tr.mapping.map(pos));
    rich.updateState(rich.state.apply(tr));
    if (tr.docChanged && !updating && session.phase === 'ready') {
      const before = source.state.doc.toString();
      const after = defaultMarkdownSerializer.serialize(rich.state.doc);
      if (before !== after) {
        lastText = after;
        updating = true;
        try { source.dispatch({changes: textChange(before, after)}); }
        finally { updating = false; }
      }
    }
  }
  const editor = mountMarkdown(root, host, endpoint, head, cursors, {
    onChange(view, currentSession) {
      if (!view) return;
      source = view; session = currentSession;
      if (updating) return;
      const text = view.state.doc.toString();
      // Acknowledgments and cursor notifications must not reparse away transient
      // rich-text structure, such as a new empty paragraph awaiting typing.
      if (rich && text === lastText) {
        rich.setProps({editable: () => session.phase === 'ready'});
        return;
      }
      lastText = text;
      const doc = defaultMarkdownParser.parse(text);
      if (!rich) {
        rich = new EditorView(root.querySelector('#richtext'), {
          state: EditorState.create({schema, doc, plugins}),
          editable: () => session.phase === 'ready',
          attributes: {'aria-label': 'Rich text', role: 'textbox', 'aria-multiline': 'true'},
          dispatchTransaction: transaction,
        });
        host.pmView = rich;
        drops = fileDrops(rich.dom, {
          ready: () => session.phase === 'ready', epoch: () => session.epoch,
          position: event => rich.posAtCoords({left: event.clientX, top: event.clientY})?.pos,
          insert(pos, files) {
            const nodes = files.map(file => file.image
              ? schema.nodes.image.create({src: file.url, alt: file.name})
              : schema.text(file.name, [schema.marks.link.create({href: file.url})]));
            rich.dispatch(rich.state.tr.replaceRange(pos, pos, new Slice(Fragment.fromArray(nodes), 0, 0)));
          },
        });
      } else if (!rich.state.doc.eq(doc)) {
        // Replace only the changed tree region, mapping the independent rich
        // selection through source/remote edits. Don't add these to PM undo.
        const tr = updateRichDocument(rich.state, doc);
        updating = true;
        try { transaction(tr); } finally { updating = false; }
      }
      rich.setProps({editable: () => session.phase === 'ready'});
    },
  });
  return {
    update: editor.update,
    dispose() { drops?.dispose(); rich?.destroy(); host.pmView = null; editor.dispose(); },
  };
}
