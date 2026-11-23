import {StateEffect, StateField, ChangeSet} from '@codemirror/state';
import {EditorView, Decoration, WidgetType} from '@codemirror/view';
import {sendableUpdates} from '@codemirror/collab';
import {createCursorSender as createSender} from '../shared/cursor-sender.js';

export function pendingMap(s) {
  const updates = sendableUpdates(s.state);
  return updates.reduce((map, u) => map.compose(u.changes),
    ChangeSet.empty(updates[0]?.changes.length ?? s.state.doc.length));
}
export function cursorPayload(s) {
  if (!s.state || s.phase !== 'ready') return null;
  const back = pendingMap(s).invertedDesc, sel = s.state.selection.main;
  return {instance: s.instance, epoch: s.epoch, version: s.version,
    anchor: back.mapPos(sel.anchor, -1), head: back.mapPos(sel.head, -1)};
}
export function remotePositions(s, packet) {
  if (!s.state || packet?.epoch !== s.epoch) return [];
  const map = pendingMap(s), clamp = p => Math.max(0, Math.min(s.state.doc.length, p));
  return Object.entries(packet.peers || {}).flatMap(([instance, c]) => {
    if (instance === s.instance || c.epoch !== s.epoch || c.version !== s.version) return [];
    return [{...c, instance, anchor: clamp(map.mapPos(c.anchor, 1)), head: clamp(map.mapPos(c.head, 1))}];
  });
}
export const remoteCursorEffect = StateEffect.define();
class Caret extends WidgetType {
  constructor(cursor) { super(); this.cursor = cursor; }
  eq(other) { return JSON.stringify(this.cursor) === JSON.stringify(other.cursor); }
  toDOM(view) {
    const c = this.cursor, el = view.dom.ownerDocument.createElement('span');
    el.className = 'cm-remote-caret'; el.style.setProperty('--cursor-color', c.color);
    el.setAttribute('aria-hidden', 'true'); el.contentEditable = 'false'; el.dataset.instance = c.instance;
    const label = el.appendChild(view.dom.ownerDocument.createElement('span'));
    label.className = 'cm-remote-label'; label.textContent = c.user;
    return el;
  }
}
export const cursorField = StateField.define({
  create: () => Decoration.none,
  update(old, tr) {
    let result = old.map(tr.changes);
    for (const effect of tr.effects) if (effect.is(remoteCursorEffect)) {
      const ranges = [];
      for (const c of effect.value) {
        if (c.anchor !== c.head) ranges.push(Decoration.mark({class: 'cm-remote-selection',
          attributes: {style: `--cursor-color:${c.color}`}}).range(Math.min(c.anchor, c.head), Math.max(c.anchor, c.head)));
        ranges.push(Decoration.widget({widget: new Caret(c), side: 1}).range(c.head));
      }
      result = Decoration.set(ranges, true);
    }
    return result;
  },
  provide: field => EditorView.decorations.from(field),
});
export const createCursorSender = options => createSender({payload: cursorPayload, ...options});
