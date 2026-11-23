import {test} from 'node:test';
import assert from 'node:assert/strict';
import {Session} from '../src/protocol.js';
import {createSync} from '../src/sync.js';

const doc = {type: 'doc', content: [{type: 'paragraph', content: [{type: 'text', text: 'hello'}]}]};

// In-memory stand-in for /collab/:id with the authority's version/stale/idempotency rules.
function fakeServer() {
  const s = {epoch: 'e', doc, log: [], requests: new Map(), calls: [], down: false};
  const json = body => ({ok: true, status: 200, json: async () => structuredClone(body)});
  s.fetch = async (url, opts = {}) => {
    s.calls.push(`${opts.method || 'GET'} ${url}`);
    if (s.down) throw new TypeError('network down');
    const u = new URL(url, 'http://x');
    if (u.pathname === '/collab/d') return json({epoch: s.epoch, version: s.log.length, doc: s.doc});
    if (u.pathname === '/collab/d/steps' && !opts.method) {
      const since = Number(u.searchParams.get('since'));
      if (since > s.log.length) return json({epoch: s.epoch, from: since, to: s.log.length, steps: [], 'client-ids': [], gap: 'future'});
      const e = s.log.slice(since);
      return json({epoch: s.epoch, from: since, to: s.log.length, steps: e.map(x => x.step), 'client-ids': e.map(x => x.id)});
    }
    const r = JSON.parse(opts.body);
    if (s.requests.has(r['request-id'])) return json(s.requests.get(r['request-id']));
    let out;
    if (r.version !== s.log.length) out = {'request-id': r['request-id'], status: 'stale', current: s.log.length};
    else {
      for (const step of r.steps) s.log.push({step, id: r.instance});
      out = {'request-id': r['request-id'], status: 'accepted', from: r.version, to: s.log.length, current: s.log.length};
    }
    s.requests.set(r['request-id'], out);
    if (s.dropResponse) { s.dropResponse = false; throw new TypeError('response lost'); }
    return json(out);
  };
  return s;
}

// Timers are collected and run explicitly so tests are deterministic.
function client(server, instance) {
  const timers = [];
  const session = new Session({instance});
  const sync = createSync({session, endpoint: '/collab/d', fetch: server.fetch,
    setTimeout: (f, ms) => { timers.push({f, ms}); return timers.length; }, clearTimeout: () => {}});
  return {session, sync, timers, type(text, pos = 1) {
    session.apply(session.state.tr.insertText(text, pos));
    sync.kick();
  }};
}
const settle = async c => { await c.sync.idle(); };

test('boots from the snapshot endpoint on start', async () => {
  const srv = fakeServer(), a = client(srv, 'a');
  a.sync.start();
  await settle(a);
  assert.equal(a.session.state.doc.textContent, 'hello');
  assert.deepEqual(srv.calls, ['GET /collab/d']);
});

test('local edits are posted; the own steps are pulled after acceptance', async () => {
  const srv = fakeServer(), a = client(srv, 'a');
  a.sync.start(); await settle(a);
  a.type('A'); await settle(a);
  assert.equal(srv.log.length, 1);
  assert.equal(a.session.version, 1);
  assert.equal(a.session.pending, 0);
  assert.deepEqual(srv.calls.slice(1), ['POST /collab/d/steps', 'GET /collab/d/steps?since=0']);
});

test('a version notification pulls remote steps; stale notifications cost nothing', async () => {
  const srv = fakeServer(), a = client(srv, 'a'), b = client(srv, 'b');
  a.sync.start(); b.sync.start(); await settle(a); await settle(b);
  a.type('A'); await settle(a);
  b.sync.notify({epoch: 'e', version: 1}); await settle(b);
  assert.equal(b.session.state.doc.textContent, 'Ahello');
  const n = srv.calls.length;
  b.sync.notify({epoch: 'e', version: 1}); b.sync.notify({epoch: 'e', version: 0}); await settle(b);
  assert.equal(srv.calls.length, n);
});

test('concurrent edits rebase and converge', async () => {
  const srv = fakeServer(), a = client(srv, 'a'), b = client(srv, 'b');
  a.sync.start(); b.sync.start(); await settle(a); await settle(b);
  a.session.apply(a.session.state.tr.insertText('A', 1));
  b.session.apply(b.session.state.tr.insertText('B', 1));
  a.sync.kick(); b.sync.kick();
  await settle(a); await settle(b);
  a.sync.notify({epoch: 'e', version: srv.log.length}); await settle(a);
  assert.equal(srv.log.length, 2);
  assert.deepEqual(a.session.state.doc.toJSON(), b.session.state.doc.toJSON());
  assert.equal(a.session.pending + b.session.pending, 0);
});

test('a missed notification is repaired by the periodic check', async () => {
  const srv = fakeServer(), a = client(srv, 'a'), b = client(srv, 'b');
  a.sync.start(); b.sync.start(); await settle(a); await settle(b);
  a.type('A'); await settle(a);
  const poll = b.timers.filter(t => t.ms >= 1000).at(-1);
  assert.ok(poll, 'a periodic check is scheduled');
  poll.f(); await settle(b);
  assert.equal(b.session.state.doc.textContent, 'Ahello');
});

test('a lost response is retried with the same request id and applied once', async () => {
  const srv = fakeServer(), a = client(srv, 'a');
  a.sync.start(); await settle(a);
  srv.dropResponse = true;
  a.type('A'); await settle(a);
  assert.equal(srv.log.length, 1);
  assert.ok(a.session.inFlight, 'request kept for retry');
  const id = a.session.inFlight['request-id'];
  a.timers.at(-1).f(); await settle(a);
  assert.equal(srv.log.length, 1, 'idempotent retry');
  assert.equal(a.session.version, 1);
  assert.equal(a.session.pending, 0);
  assert.ok([...srv.requests.keys()].every(k => k === id));
});

test('network failures back off and recover', async () => {
  const srv = fakeServer(), a = client(srv, 'a');
  srv.down = true;
  a.sync.start(); await settle(a);
  assert.equal(a.session.state, null);
  const [t1] = a.timers.slice(-1);
  t1.f(); await settle(a);
  const [t2] = a.timers.slice(-1);
  assert.ok(t2.ms > t1.ms, 'backoff grows');
  srv.down = false;
  t2.f(); await settle(a);
  assert.equal(a.session.state.doc.textContent, 'hello');
});

test('requests are serialized: one HTTP call at a time', async () => {
  const srv = fakeServer(), a = client(srv, 'a');
  let open = 0, max = 0;
  const inner = srv.fetch;
  srv.fetch = async (...args) => { open++; max = Math.max(max, open); try { await new Promise(r => setImmediate(r)); return await inner(...args); } finally { open--; } };
  const c = {session: new Session({instance: 'a'})};
  const sync = createSync({session: c.session, endpoint: '/collab/d', fetch: srv.fetch, setTimeout: () => 0, clearTimeout: () => {}});
  sync.start(); await sync.idle();
  c.session.apply(c.session.state.tr.insertText('A', 1)); sync.kick();
  sync.notify({epoch: 'e', version: 0}); sync.kick();
  await sync.idle();
  assert.equal(max, 1);
  assert.equal(c.session.version, 1);
  assert.ok(a);
});

test('onChange runs after each state change so the view never lags the session', async () => {
  const srv = fakeServer();
  const session = new Session({instance: 'a'});
  const seen = [];
  const sync = createSync({session, endpoint: '/collab/d', fetch: srv.fetch,
    setTimeout: () => 0, clearTimeout: () => {}, onChange: () => seen.push(session.version)});
  sync.start(); await sync.idle();
  session.apply(session.state.tr.insertText('A', 1)); sync.kick(); await sync.idle();
  assert.ok(seen.includes(0) && seen.includes(1));
});
