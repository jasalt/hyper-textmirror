import {EditorState} from 'prosemirror-state';
import {Step} from 'prosemirror-transform';
import {collab, getVersion, receiveTransaction, sendableSteps} from 'prosemirror-collab';
import {history} from 'prosemirror-history';
import {schema} from './schema.js';

// DOM- and network-independent collaboration state for one editor instance.
// Inputs: boot snapshots, pulled step ranges, submit outcomes and version
// notifications. sync.js owns HTTP and timing. Keys match the JVM (kebab-case).
//
// Phases: loading (no document) -> ready; recovery (needs a fresh boot) ->
// ready, or draft if unsent local work had to be set aside.
export class Session {
  constructor({instance = crypto.randomUUID(), id = () => crypto.randomUUID(), plugins = [], schema: editorSchema = schema} = {}) {
    this.schema = editorSchema;
    this.instance = instance;
    this.id = id;
    this.plugins = plugins;
    this.state = null;
    this.epoch = null;
    this.inFlight = null;   // immutable request, resent unchanged until it has an outcome
    this.known = 0;         // highest version the server is known to have
    this.phase = 'loading';
    this.draft = null;
    this.needsBoot = true;
  }
  get version() { return this.state ? getVersion(this.state) : null; }
  get pending() { return this.state ? (sendableSteps(this.state)?.steps.length || 0) : 0; }
  // Version to pull up to, or null when up to date.
  get wanted() { return this.state && !this.needsBoot && this.known > this.version ? this.known : null; }
  apply(tr) { this.state = this.state.apply(tr); }

  recover(reason) {
    if (!this.draft && this.pending) {
      this.draft = {doc: this.state.doc.toJSON(), steps: sendableSteps(this.state).steps.map(s => s.toJSON()),
        version: this.version, epoch: this.epoch, reason};
    }
    this.inFlight = null;
    this.phase = 'recovery';
    this.needsBoot = true;
  }

  // An atomic {epoch version doc} snapshot. Only used when a boot is needed.
  boot({epoch, version, doc}) {
    if (!this.needsBoot) return;
    this.epoch = epoch;
    this.state = EditorState.create({schema: this.schema, doc: this.schema.nodeFromJSON(doc),
      plugins: [history(), ...this.plugins, collab({version, clientID: this.instance})]});
    this.inFlight = null;
    this.known = version;
    this.needsBoot = false;
    this.phase = this.draft ? 'draft' : 'ready';
  }

  // A notification {epoch version}. Returns whether a pull (or boot) is needed.
  behind({epoch, version}) {
    if (!this.state || this.needsBoot) return true;
    if (epoch !== this.epoch) { this.recover('epoch-changed'); return true; }
    this.known = Math.max(this.known, version);
    return this.wanted !== null;
  }

  // Steps pulled from the server: {epoch from to steps client-ids [gap]}.
  // A range may start before our version (overlapping pulls); never after it.
  receive(r) {
    if (!this.state || this.needsBoot) return;
    if (r.epoch !== this.epoch || r.gap) { this.recover(r.gap ? `gap-${r.gap}` : 'epoch-changed'); return; }
    this.known = Math.max(this.known, r.to);
    if (r.from > this.version) { this.recover('missing-prefix'); return; }
    if (r.steps.length !== r.to - r.from || r['client-ids'].length !== r.steps.length) {
      this.recover('malformed-steps'); return;
    }
    if (r.to <= this.version) return;
    const offset = this.version - r.from;
    try {
      this.apply(receiveTransaction(this.state, r.steps.slice(offset).map(s => Step.fromJSON(this.schema, s)),
        r['client-ids'].slice(offset)));
    } catch (e) { this.recover(`apply-steps: ${e.message}`); }
  }

  // The response to the in-flight request. accepted/stale settle it: its steps
  // (or the ones that made it stale) are then pulled like any other change.
  outcome(out) {
    if (!this.inFlight || out?.['request-id'] !== this.inFlight['request-id']) return;
    if (out.status === 'accepted' || out.status === 'stale') {
      this.inFlight = null;
      this.known = Math.max(this.known, out.current ?? 0, out.to ?? 0);
    } else this.recover(out.status);
  }

  // The request to send: the in-flight one again, or a new one once the session
  // has caught up with everything the server is known to have.
  request() {
    if (!this.state || this.phase !== 'ready' || this.needsBoot) return null;
    if (this.inFlight) return this.inFlight;
    if (this.wanted !== null) return null;
    const send = sendableSteps(this.state);
    if (!send) return null;
    this.inFlight = {instance: this.instance, epoch: this.epoch, version: send.version,
      'request-id': this.id(), steps: send.steps.map(s => s.toJSON())};
    return this.inFlight;
  }
}
