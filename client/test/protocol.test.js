import {test} from 'node:test';
import assert from 'node:assert/strict';
import {Session} from '../src/protocol.js';

const doc = {type: 'doc', content: [{type: 'paragraph', content: [{type: 'text', text: 'hello'}]}]};
const step = text => ({stepType: 'replace', from: 1, to: 1, slice: {content: [{type: 'text', text}]}});
const steps = (from, list, ids, extra = {}) =>
  ({epoch: 'e', from, to: from + list.length, steps: list, 'client-ids': ids, ...extra});
function fresh(instance = 'a') {
  let id = 0;
  const s = new Session({instance, id: () => `r${++id}`});
  s.boot({epoch: 'e', version: 0, doc});
  return s;
}

test('boot, edit and one immutable request in flight; retries use the same JSON', () => {
  const s = fresh();
  s.apply(s.state.tr.insertText('A', 1));
  const r = s.request();
  assert.equal(r.version, 0);
  assert.equal(r.epoch, 'e');
  assert.equal(r.instance, 'a');
  assert.equal(r.steps.length, 1);
  s.apply(s.state.tr.insertText('B', 2));
  assert.deepEqual(s.request(), r);
  assert.equal(r.steps.length, 1);
  assert.equal(s.pending, 2);
});

test('an accepted outcome before its steps keeps the request until the steps arrive', () => {
  const s = fresh();
  s.apply(s.state.tr.insertText('A', 1));
  const r = s.request();
  s.outcome({'request-id': r['request-id'], status: 'accepted', from: 0, to: 1, current: 1});
  assert.equal(s.inFlight, null, 'nothing to resend');
  assert.equal(s.pending, 1, 'steps stay unconfirmed until pulled');
  assert.equal(s.request(), null, 'no new request while waiting for its own steps');
  assert.equal(s.wanted, 1);
  s.receive(steps(0, r.steps, ['a']));
  s.receive(steps(0, r.steps, ['a']));
  assert.equal(s.version, 1);
  assert.equal(s.pending, 0);
  assert.equal(s.state.doc.textContent, 'Ahello');
});

test('steps from a pull may cover an older prefix; two clients rebase and converge', () => {
  const a = fresh('a'), b = fresh('b');
  a.apply(a.state.tr.insertText('A', 1));
  b.apply(b.state.tr.insertText('B', 1));
  const ar = a.request(), br = b.request();
  a.outcome({'request-id': ar['request-id'], status: 'accepted', from: 0, to: 1, current: 1});
  b.outcome({'request-id': br['request-id'], status: 'stale', current: 1});
  assert.equal(b.inFlight, null);
  assert.equal(b.request(), null, 'a stale request waits for the missing steps');
  b.receive(steps(0, ar.steps, ['a']));
  const rebased = b.request();
  assert.notEqual(rebased['request-id'], br['request-id']);
  assert.equal(rebased.version, 1);
  b.outcome({'request-id': rebased['request-id'], status: 'accepted', from: 1, to: 2, current: 2});
  const all = [...ar.steps, ...rebased.steps];
  a.receive(steps(0, all, ['a', 'b']));
  b.receive(steps(1, rebased.steps, ['b']));
  assert.deepEqual(a.state.doc.toJSON(), b.state.doc.toJSON());
  assert.equal(b.pending, 0);
  assert.equal(a.version, 2);
});

test('outcomes for other requests are ignored', () => {
  const s = fresh();
  s.apply(s.state.tr.insertText('A', 1));
  const r = s.request();
  s.outcome({'request-id': 'old', status: 'invalid', reason: 'x'});
  assert.equal(s.phase, 'ready');
  assert.deepEqual(s.inFlight, r);
});

test('notifications drive what to pull; stale notifications are harmless', () => {
  const s = fresh();
  assert.equal(s.behind({epoch: 'e', version: 0}), false);
  assert.equal(s.behind({epoch: 'e', version: 3}), true);
  assert.equal(s.wanted, 3);
  s.receive(steps(0, [step('X'), step('Y'), step('Z')], ['o', 'o', 'o']));
  assert.equal(s.behind({epoch: 'e', version: 2}), false, 'older notification after a pull');
  assert.equal(s.version, 3);
});

test('a pull result missing a prefix or malformed requests recovery', () => {
  const s = fresh();
  s.receive(steps(2, [step('X')], ['o']));
  assert.equal(s.phase, 'recovery');
  assert.equal(s.request(), null);
  const t = fresh();
  t.receive({...steps(0, [step('X')], ['o']), 'client-ids': []});
  assert.equal(t.phase, 'recovery');
});

test('epoch/gap recovery retains a draft rather than silently replaying stale positions', () => {
  const s = fresh();
  s.apply(s.state.tr.insertText('unsaved', 1));
  s.receive({...steps(0, [], []), gap: 'truncated'});
  assert.equal(s.phase, 'recovery');
  assert.equal(s.needsBoot, true);
  assert.equal(s.draft.steps.length, 1);
  const changed = {type: 'doc', content: [{type: 'paragraph', content: [{type: 'text', text: 'new server document'}]}]};
  s.boot({epoch: 'new-epoch', version: 5, doc: changed});
  assert.equal(s.state.doc.textContent, 'new server document');
  assert.equal(s.draft.doc.content[0].content[0].text, 'unsavedhello');
  assert.equal(s.phase, 'draft');
  assert.equal(s.request(), null);
});

test('a notification with another epoch requests recovery', () => {
  const s = fresh();
  assert.equal(s.behind({epoch: 'other', version: 0}), true);
  assert.equal(s.phase, 'recovery');
  assert.equal(s.needsBoot, true);
});

test('invalid and wrong-epoch outcomes preserve the local draft and disable sending', () => {
  for (const status of ['invalid', 'wrong-epoch', 'conflict', 'forbidden']) {
    const s = fresh();
    s.apply(s.state.tr.insertText('bad', 1));
    const r = s.request();
    s.outcome({'request-id': r['request-id'], status, reason: 'bad step'});
    assert.equal(s.phase, 'recovery', status);
    assert.equal(s.draft.doc.content[0].content[0].text, 'badhello');
    assert.equal(s.request(), null);
  }
});
