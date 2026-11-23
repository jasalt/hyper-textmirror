import {test} from 'node:test';
import assert from 'node:assert/strict';
import {Session} from '../src/markdown/protocol.js';
import {cursorPayload, remotePositions, cursorField, remoteCursorEffect} from '../src/markdown/cursors.js';
import {createSync} from '../src/sync.js';

const boot = {epoch: 'epoch', version: 0, text: 'abc'};
const fresh = instance => { const s = new Session({instance, extensions: [cursorField]}); s.boot(boot); return s; };
const edit = (s, pos, insert) => s.apply(s.state.update({changes: {from: pos, insert}}));
const range = (updates, from = 0) => ({epoch: 'epoch', from, to: from + updates.length, updates});

test('CM immutable retries, concurrent rebasing and convergence', () => {
  const a = fresh('a'), b = fresh('b');
  edit(a, 1, 'X'); edit(b, 1, 'Y');
  const first = a.request(), stale = b.request();
  assert.equal(a.request(), first);
  a.outcome({'request-id': first['request-id'], status: 'accepted', current: 1});
  a.receive(range(first.updates)); b.receive(range(first.updates));
  b.outcome({'request-id': stale['request-id'], status: 'stale', current: 1});
  const retry = b.request();
  assert.equal(retry.version, 1);
  assert.notEqual(retry['request-id'], stale['request-id']);
  b.outcome({'request-id': retry['request-id'], status: 'accepted', current: 2});
  a.receive(range(retry.updates, 1)); b.receive(range(retry.updates, 1));
  assert.equal(a.state.doc.toString(), b.state.doc.toString());
  assert.equal(a.pending + b.pending, 0);
});
test('CM gaps and epochs preserve a plaintext draft', () => {
  const s = fresh('a'); edit(s, 0, 'draft');
  s.receive({...range([]), gap: 'truncated'});
  assert.equal(s.draft.text, 'draftabc');
  s.boot({...boot, epoch: 'new'});
  assert.equal(s.phase, 'draft'); assert.equal(s.request(), null);
});
test('CM cursors invert all pending edits and map remote coordinates', () => {
  const s = fresh('a'); edit(s, 1, '😀'); edit(s, 3, 'X');
  s.apply(s.state.update({selection: {anchor: 4}}));
  assert.equal(cursorPayload(s).head, 1);
  const packet = {epoch: 'epoch', version: 0, peers: {
    b: {epoch: 'epoch', version: 0, anchor: 1, head: 2, user: 'B', color: '#123456'},
    a: {epoch: 'epoch', version: 0, anchor: 0, head: 0},
    future: {epoch: 'epoch', version: 1, anchor: 0, head: 0},
  }};
  const positions = remotePositions(s, packet);
  assert.equal(positions.length, 1); assert.equal(positions[0].anchor, 4);
  assert.equal(positions[0].head, 5);
  s.apply(s.state.update({effects: remoteCursorEffect.of(positions)}));
  assert.equal(s.state.field(cursorField).size, 2);
  edit(s, 0, 'Z');
  const ranges = []; s.state.field(cursorField).between(0, s.state.doc.length, (from,to) => ranges.push([from,to]));
  assert.deepEqual(ranges, [[5,6],[6,6]]);
});
test('CM session uses shared HTTP driver with updates endpoints', async () => {
  const s = new Session({instance: 'a'}), calls = [], log = [];
  const sync = createSync({session: s, endpoint: '/md', changesPath: 'updates',
    setTimeout: () => 1, clearTimeout() {},
    fetch: async (url, init) => {
      calls.push(url);
      if (url === '/md') return {ok: true, json: async () => boot};
      if (init) {
        const r = JSON.parse(init.body); log.push(...r.updates);
        return {ok: true, json: async () => ({'request-id': r['request-id'], status: 'accepted', current: log.length})};
      }
      return {ok: true, json: async () => range(log)};
    }});
  sync.start(); await sync.idle(); edit(s, 0, '# '); sync.kick(); await sync.idle();
  assert.equal(s.pending, 0); assert.equal(s.version, 1);
  assert.ok(calls.includes('/md/updates')); sync.stop();
});
