import {test} from 'node:test';
import assert from 'node:assert/strict';
import {TextSelection} from 'prosemirror-state';
import {Session} from '../src/protocol.js';
import {cursorPayload, remotePositions, cursorPlugin, cursorKey, createCursorSender} from '../src/cursors.js';
const doc = {type:'doc',content:[{type:'paragraph',content:[{type:'text',text:'hello'}]}]};
function session() { const s = new Session({instance:'self', plugins:[cursorPlugin()]}); s.boot({epoch:'e',version:0,doc}); return s; }
const peers = (s, p) => ({epoch:'e',version:s.version,peers:{other:{epoch:'e',version:s.version,anchor:3,head:5,user:'Other',color:'#be185d',...p}}});

test('cursor sender coalesces, never retries stale positions and removes on stop', async () => {
  const s=session(), timers=[], calls=[]; let release;
  const sender=createCursorSender({session:s,endpoint:'/d',focused:()=>true,
    setTimeout:f=>{timers.push(f);return f;},clearTimeout:()=>{},setInterval:()=>1,clearInterval:()=>{},
    fetch:(url,opts)=>{calls.push(JSON.parse(opts.body));return new Promise(r=>{release=r;});}});
  sender.kick(); sender.kick(); assert.equal(timers.length,1);
  const first=timers.shift()();
  s.apply(s.state.tr.setSelection(TextSelection.create(s.state.doc,4)));
  sender.kick(); await timers.shift()(); assert.equal(calls.length,1);
  release({ok:true}); await first;
  const second=timers.shift()(); assert.equal(calls[1].head,4);
  release({ok:true}); await second;
  sender.stop(); assert.equal(calls.at(-1).hidden,true);
  release({ok:true});
});

test('sender maps selection backwards through ALL pending steps', () => {
  const s = session();
  s.apply(s.state.tr.insertText('XX',1));
  s.apply(s.state.tr.insertText('Y',4));
  s.apply(s.state.tr.setSelection(TextSelection.create(s.state.doc,6,8)));
  assert.deepEqual(cursorPayload(s), {instance:'self',epoch:'e',version:0,anchor:3,head:5});
});
test('receiver maps through pending steps, excludes itself and clamps', () => {
  const s = session(); s.apply(s.state.tr.insertText('XX',1));
  const p = peers(s); p.peers.self = p.peers.other;
  const [c] = remotePositions(s,p);
  assert.equal(c.instance,'other'); assert.equal(c.anchor,5); assert.equal(c.head,7);
  const [end] = remotePositions(s,peers(s,{anchor:-100,head:999}));
  assert.equal(end.anchor,1); assert.equal(end.head,8);
});
test('future, older and wrong-epoch cursors are not rendered', () => {
  const s = session();
  for (const p of [{version:1},{version:-1},{epoch:'old'}]) assert.equal(remotePositions(s,peers(s,p)).length,0);
});
test('decoration plugin maps a remote caret through local changes and deletion', () => {
  const s = session();
  s.apply(s.state.tr.setMeta(cursorKey,remotePositions(s,peers(s))));
  assert.equal(cursorKey.getState(s.state).find().length,2);
  s.apply(s.state.tr.insertText('XX',1));
  assert.equal(cursorKey.getState(s.state).find().find(d=>d.spec.remoteCaret).from,7);
  s.apply(s.state.tr.delete(1,8));
  assert.ok(cursorKey.getState(s.state).find().every(d=>d.from<=s.state.doc.content.size));
});
