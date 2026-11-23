import {EditorState} from 'prosemirror-state';
import {Step} from 'prosemirror-transform';
import {collab, getVersion, receiveTransaction, sendableSteps} from 'prosemirror-collab';
import {history} from 'prosemirror-history';
import {schema} from './schema.js';

// DOM-independent protocol state. Network delivery/timeout scheduling is owned by
// editor.js. All requests and feeds use the same kebab-case keys as the JVM.
export class Session {
  constructor({instance = crypto.randomUUID(), id = () => crypto.randomUUID(), plugins = []} = {}) {
    this.instance = instance;
    this.id = id;
    this.plugins = plugins;
    this.state = null;
    this.epoch = null;
    this.inFlight = null;
    this.outcomes = {};
    this.phase = 'loading';
    this.draft = null;
    this.needsResync = false;
  }
  get version() { return this.state ? getVersion(this.state) : null; }
  get pending() { return this.state ? (sendableSteps(this.state)?.steps.length || 0) : 0; }
  apply(tr) { this.state = this.state.apply(tr); }
  recover(reason) {
    if (!this.draft && this.pending) {
      this.draft = {doc: this.state.doc.toJSON(), steps: sendableSteps(this.state).steps.map(s => s.toJSON()),
        version: this.version, epoch: this.epoch, reason};
    }
    this.phase = 'recovery';
    this.needsResync = true;
  }
  receive(f) {
    if (!f || f.instance !== this.instance) return;
    if (f.boot && (!this.state || this.needsResync)) {
      this.epoch = f.epoch;
      this.state = EditorState.create({schema, doc: schema.nodeFromJSON(f.boot.doc),
        plugins: [history(), ...this.plugins, collab({version: f.boot.version, clientID: this.instance})]});
      this.inFlight = null;
      this.outcomes = {};
      this.needsResync = false;
      this.phase = this.draft ? 'draft' : 'ready';
    }
    if (!this.state) return;
    if (f.epoch !== this.epoch || f.gap || f['epoch-changed']) {
      this.recover('epoch-or-gap');
      return;
    }
    if (this.needsResync) return;
    if (f.from > this.version) { this.recover('missing-prefix'); return; }
    if (f.to > this.version) {
      const offset = this.version - f.from;
      if (f.steps.length !== f.to - f.from || f['client-ids'].length !== f.steps.length) {
        this.recover('malformed-feed'); return;
      }
      try {
        this.apply(receiveTransaction(this.state, f.steps.slice(offset).map(s => Step.fromJSON(schema, s)),
          f['client-ids'].slice(offset)));
      } catch (e) { this.recover(`apply-feed: ${e.message}`); return; }
    }
    Object.assign(this.outcomes, f.outcomes);
    if (this.inFlight) {
      const out = this.outcomes[this.inFlight['request-id']];
      if (out?.status === 'accepted' && this.version >= out.to) this.inFlight = null;
      else if (out?.status === 'stale' && this.version >= out.current) this.inFlight = null;
      else if (out && !['accepted', 'stale'].includes(out.status)) this.recover(out.status);
    }
  }
  request() {
    if (!this.state || this.phase !== 'ready') return null;
    if (this.inFlight) return this.inFlight;
    const send = sendableSteps(this.state);
    if (!send) return null;
    this.inFlight = {instance: this.instance, epoch: this.epoch, version: send.version,
      'request-id': this.id(), steps: send.steps.map(s => s.toJSON())};
    return this.inFlight;
  }
  ack() {
    const ids = Object.keys(this.outcomes).filter(id => {
      const o = this.outcomes[id];
      return o.status === 'accepted' ? this.version >= o.to
        : o.status === 'stale' ? this.version >= o.current : true;
    });
    return {instance: this.instance, epoch: this.epoch, version: this.version, 'outcome-ids': ids};
  }
}
