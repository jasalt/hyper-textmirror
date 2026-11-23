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

// Latest-value-wins, one cursor request at a time. Never retry an old position.
export function createCursorSender({session,endpoint,focused,fetch:send=(...a)=>globalThis.fetch(...a),
  setTimeout:later=globalThis.setTimeout,clearTimeout:cancel=globalThis.clearTimeout,
  setInterval:repeat=globalThis.setInterval,clearInterval:cancelRepeat=globalThis.clearInterval}) {
  let timer=null, busy=false, dirty=false, stopped=false, last='', lastSent=0;
  function kick() { dirty=true; if(!stopped && !timer) timer=later(flush,80); }
  async function flush() {
    timer=null;
    if(stopped || busy) return;
    const payload=focused() ? cursorPayload(session) : {instance:session.instance,hidden:true};
    if(!payload) return;
    const json=JSON.stringify(payload);
    if(json===last && Date.now()-lastSent<9000) {dirty=false; return;}
    busy=true; dirty=false;
    try {
      const r=await send(`${endpoint}/cursors`,{method:'POST',headers:{'Content-Type':'application/json'},body:json});
      if(r.ok) {last=json;lastSent=Date.now();}
    } catch (_) { /* next movement or heartbeat sends fresh positions */ }
    finally {busy=false; if(dirty) kick();}
  }
  const heartbeat=repeat(kick,10000);
  return {kick,stop(){if(stopped) return; stopped=true;cancelRepeat(heartbeat);cancel(timer);
    // Best effort removal; TTL handles crashes and failed unload requests.
    send(`${endpoint}/cursors`,{method:'POST',headers:{'Content-Type':'application/json'},
      body:JSON.stringify({instance:session.instance,hidden:true}),keepalive:true}).catch(()=>{});
  }};
}
