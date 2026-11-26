import {schema, defaultMarkdownParser} from 'prosemirror-markdown';
import {Slice} from 'prosemirror-model';
import {inputRules, wrappingInputRule, textblockTypeInputRule} from 'prosemirror-inputrules';
import {keymap} from 'prosemirror-keymap';
import {Plugin} from 'prosemirror-state';
import {splitListItem, liftListItem, sinkListItem} from 'prosemirror-schema-list';
import {mount as mountEditor} from '../editor.js';

export function mount(root, host, endpoint, head, cursors) {
  return mountEditor(root, host, endpoint, head, cursors, {schema, plugins: [
    inputRules({rules: [
      wrappingInputRule(/^\s*>\s$/, schema.nodes.blockquote),
      wrappingInputRule(/^\s*([-+*])\s$/, schema.nodes.bullet_list),
      wrappingInputRule(/^(\d+)\.\s$/, schema.nodes.ordered_list, m => ({order: +m[1]}),
        (m, node) => node.childCount + node.attrs.order === +m[1]),
      textblockTypeInputRule(/^(#{1,6})\s$/, schema.nodes.heading, m => ({level: m[1].length})),
      textblockTypeInputRule(/^```$/, schema.nodes.code_block),
    ]}),
    keymap({'Enter': splitListItem(schema.nodes.list_item),
      'Mod-[': liftListItem(schema.nodes.list_item), 'Mod-]': sinkListItem(schema.nodes.list_item)}),
    // Pasted Markdown is parsed into the same CommonMark schema as the authority.
    new Plugin({props: {clipboardTextParser: text =>
      Slice.maxOpen(defaultMarkdownParser.parse(text).content)}}),
  ]});
}
