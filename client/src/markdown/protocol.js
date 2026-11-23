import {EditorState, ChangeSet} from '@codemirror/state';
import {collab, getSyncedVersion, sendableUpdates, receiveUpdates} from '@codemirror/collab';

// Same transport-facing interface as the PM session, but no shared editor state.
export class Session {
  constructor({instance = crypto.randomUUID(), id = () => crypto.randomUUID(), extensions = []} = {}) {
    Object.assign(this, {instance, id, extensions, state: null, epoch: null, inFlight: null,
      known: 0, phase: 'loading', draft: null, needsBoot: true});
  }
  get version() { return this.state ? getSyncedVersion(this.state) : null; }
  get pending() { return this.state ? sendableUpdates(this.state).length : 0; }
  get wanted() { return this.state && !this.needsBoot && this.known > this.version ? this.known : null; }
  apply(transaction) { this.state = transaction.state; }
  recover(reason) {
    if (!this.draft && this.pending) this.draft = {text: this.state.doc.toString(),
      version: this.version, epoch: this.epoch, reason};
    this.inFlight = null; this.phase = 'recovery'; this.needsBoot = true;
  }
  boot({epoch, version, text}) {
    if (!this.needsBoot) return;
    this.epoch = epoch;
    this.state = EditorState.create({doc: text,
      extensions: [...this.extensions, collab({startVersion: version, clientID: this.instance})]});
    this.inFlight = null; this.known = version; this.needsBoot = false;
    this.phase = this.draft ? 'draft' : 'ready';
  }
  behind({epoch, version}) {
    if (!this.state || this.needsBoot) return true;
    if (epoch !== this.epoch) { this.recover('epoch-changed'); return true; }
    this.known = Math.max(this.known, version);
    return this.wanted !== null;
  }
  receive(r) {
    if (!this.state || this.needsBoot) return;
    if (r.epoch !== this.epoch || r.gap) { this.recover(r.gap ? `gap-${r.gap}` : 'epoch-changed'); return; }
    this.known = Math.max(this.known, r.to);
    if (r.from > this.version) { this.recover('missing-prefix'); return; }
    if (!Array.isArray(r.updates) || r.updates.length !== r.to - r.from) {
      this.recover('malformed-updates'); return;
    }
    if (r.to <= this.version) return;
    try {
      this.apply(receiveUpdates(this.state, r.updates.slice(this.version - r.from).map(u =>
        ({clientID: u.clientID, changes: ChangeSet.fromJSON(u.changes)}))));
    } catch (e) { this.recover(`apply-updates: ${e.message}`); }
  }
  outcome(out) {
    if (!this.inFlight || out?.['request-id'] !== this.inFlight['request-id']) return;
    if (out.status === 'accepted' || out.status === 'stale') {
      this.inFlight = null;
      this.known = Math.max(this.known, out.current ?? 0, out.to ?? 0);
    } else this.recover(out.status);
  }
  request() {
    if (!this.state || this.phase !== 'ready' || this.needsBoot) return null;
    if (this.inFlight) return this.inFlight;
    if (this.wanted !== null) return null;
    const updates = sendableUpdates(this.state);
    if (!updates.length) return null;
    this.inFlight = {instance: this.instance, epoch: this.epoch, version: this.version,
      'request-id': this.id(), updates: updates.map(u => ({clientID: u.clientID, changes: u.changes.toJSON()}))};
    return this.inFlight;
  }
}
