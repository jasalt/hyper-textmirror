import {createCursorSender as createSender} from './shared/cursor-sender.js';
import {Mapping} from 'prosemirror-transform';
import {sendableSteps} from 'prosemirror-collab';
import {Plugin, PluginKey, TextSelection} from 'prosemirror-state';
import {Decoration, DecorationSet} from 'prosemirror-view';

const pendingMap = s => new Mapping((sendableSteps(s.state)?.steps || []).map(s=>s.getMap()));
export function cursorPayload(s) {
  if (!s.state || s.phase !== 'ready') return null;
  const back = pendingMap(s).invert(), sel = s.state.selection;
  return {instance:s.instance,epoch:s.epoch,version:s.version,
    anchor:back.map(sel.anchor,-1),head:back.map(sel.head,-1)};
}
export function remotePositions(s, packet) {
  if (!s.state || packet?.epoch !== s.epoch) return [];
  const mapping = pendingMap(s), doc = s.state.doc;
  const clamp = p=>Math.max(0,Math.min(doc.content.size,p));
  return Object.entries(packet.peers || {}).flatMap(([instance,c])=>{
    if (instance === s.instance || c.epoch !== s.epoch || c.version !== s.version) return [];
    const sel = TextSelection.between(doc.resolve(clamp(mapping.map(c.anchor,1))),
      doc.resolve(clamp(mapping.map(c.head,1))));
    return [{...c,instance,anchor:sel.anchor,head:sel.head}];
  });
}
export const cursorKey = new PluginKey('remote-cursors');
export function cursorPlugin() {
  return new Plugin({key:cursorKey,state:{
    init:()=>DecorationSet.empty,
    apply(tr, old) {
      const cursors = tr.getMeta(cursorKey);
      if (!cursors) return old.map(tr.mapping,tr.doc);
      const decorations = [];
      for (const c of cursors) {
        if(c.anchor !== c.head) decorations.push(Decoration.inline(Math.min(c.anchor,c.head),Math.max(c.anchor,c.head),
          {class:'pm-remote-selection',style:`--cursor-color:${c.color}`}));
        decorations.push(Decoration.widget(c.head, view=>{
          const el = view.dom.ownerDocument.createElement('span');
          el.className='pm-remote-caret'; el.style.setProperty('--cursor-color',c.color);
          el.contentEditable='false'; el.setAttribute('aria-hidden','true');
          el.dataset.instance=c.instance;
          const label=el.appendChild(view.dom.ownerDocument.createElement('span'));
          label.className='pm-remote-label'; label.textContent=c.user;
          return el;
        },{key:`${c.instance}:${c.color}:${c.user}`,side:1,remoteCaret:true}));
      }
      return DecorationSet.create(tr.doc,decorations);
    }
  },props:{decorations:state=>cursorKey.getState(state)}});
}

export const createCursorSender = options => createSender({payload: cursorPayload, ...options});
