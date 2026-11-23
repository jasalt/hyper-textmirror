import {test} from 'node:test';
import assert from 'node:assert/strict';
import {Session} from '../src/protocol.js';

const doc = {type: 'doc', content: [{type: 'paragraph', content: [{type: 'text', text: 'hello'}]}]};
const step = text => ({stepType: 'replace', from: 1, to: 1, slice: {content: [{type: 'text', text}]}});
const boot = (s, epoch = 'e') => s.receive({instance: s.instance, epoch,
  boot: {version: 0, doc}, from: 0, to: 0, steps: [], 'client-ids': [], outcomes: {}});
const feed = (s, from, steps, ids, outcomes = {}) => ({instance: s.instance,
  epoch: 'e', from, to: from + steps.length, steps, 'client-ids': ids, outcomes});
function fresh(instance = 'a') {
  let id = 0;
  const s = new Session({instance, id: () => `r${++id}`});
  boot(s);
  return s;
}

test('boot, edit and one immutable request in flight; retries use the same JSON', () => {
  const s = fresh();
  s.apply(s.state.tr.insertText('A', 1));
  const r = s.request();
  assert.equal(r.version, 0);
  assert.equal(r.steps.length, 1);
  s.apply(s.state.tr.insertText('B', 2));
  assert.deepEqual(s.request(), r);
  assert.equal(r.steps.length, 1);
  assert.equal(s.pending, 2);
});

test('an outcome before its steps does not settle the request; repeats are harmless', () => {
  const s = fresh();
  s.apply(s.state.tr.insertText('A', 1));
  const r = s.request(), rid = r['request-id'];
  s.receive(feed(s, 0, [], [], {[rid]: {status: 'accepted', to: 1}}));
  assert.equal(s.inFlight['request-id'], rid);
  const f = feed(s, 0, r.steps, ['a'], {[rid]: {status: 'accepted', to: 1}});
  s.receive(f);
  s.receive(f);
  assert.equal(s.version, 1);
  assert.equal(s.pending, 0);
  assert.equal(s.state.doc.textContent, 'Ahello');
  assert.equal(s.inFlight, null);
  assert.deepEqual(s.ack()['outcome-ids'], [rid]);
});

test('coalesced feeds skip prefixes; two clients rebase and converge', () => {
  const a = fresh('a'), b = fresh('b');
  a.apply(a.state.tr.insertText('A', 1));
  b.apply(b.state.tr.insertText('B', 1));
  const ar = a.request(), br = b.request();
  const f1a = feed(a, 0, ar.steps, ['a']);
  a.receive(f1a);
  b.receive(feed(b, 0, ar.steps, ['a'], {[br['request-id']]: {status: 'stale', current: 1}}));
  const rebased = b.request();
  assert.notEqual(rebased['request-id'], br['request-id']);
  assert.equal(rebased.version, 1);
  const allSteps = [...ar.steps, ...rebased.steps];
  a.receive(feed(a, 0, allSteps, ['a', 'b']));
  b.receive(feed(b, 0, allSteps, ['a', 'b'], {[rebased['request-id']]: {status: 'accepted', to: 2}}));
  assert.deepEqual(a.state.doc.toJSON(), b.state.doc.toJSON());
  assert.equal(b.pending, 0);
  assert.equal(a.version, 2);
});

test('feeds for old instances are ignored; a missing prefix requests recovery', () => {
  const s = fresh();
  s.receive({...feed(s, 0, [step('X')], ['other']), instance: 'old'});
  assert.equal(s.version, 0);
  s.receive(feed(s, 2, [step('X')], ['other']));
  assert.equal(s.phase, 'recovery');
  assert.equal(s.request(), null);
});

test('epoch/gap recovery retains a draft rather than silently replaying stale positions', () => {
  const s = fresh();
  s.apply(s.state.tr.insertText('unsaved', 1));
  s.receive({...feed(s, 0, [], []), gap: 'truncated'});
  assert.equal(s.phase, 'recovery');
  assert.equal(s.draft.steps.length, 1);
  const changed = {type: 'doc', content: [{type: 'paragraph', content: [{type: 'text', text: 'new server document'}]}]};
  s.receive({instance: 'a', epoch: 'new-epoch', boot: {version: 5, doc: changed},
    from: 5, to: 5, steps: [], 'client-ids': [], outcomes: {}});
  assert.equal(s.state.doc.textContent, 'new server document');
  assert.equal(s.draft.doc.content[0].content[0].text, 'unsavedhello');
  assert.equal(s.phase, 'draft');
  assert.equal(s.request(), null);
});

test('invalid outcome preserves the local draft and disables sending', () => {
  const s = fresh();
  s.apply(s.state.tr.insertText('bad', 1));
  const r = s.request();
  s.receive(feed(s, 0, [], [], {[r['request-id']]: {status: 'invalid', reason: 'bad step'}}));
  assert.equal(s.phase, 'recovery');
  assert.equal(s.draft.doc.content[0].content[0].text, 'badhello');
});
