import {EditorView} from 'prosemirror-view';
import {keymap} from 'prosemirror-keymap';
import {baseKeymap, toggleMark} from 'prosemirror-commands';
import {undo, redo} from 'prosemirror-history';
import {Session} from './protocol.js';
import {schema} from './schema.js';
import 'prosemirror-view/style/prosemirror.css';

const sessions = new Map();

export function mount(root, host, emit, initialFeed) {
  const key = host.id;
  const session = sessions.get(key) || new Session({plugins: [keymap({
    'Mod-z': undo, 'Mod-y': redo, 'Shift-Mod-z': redo,
    'Mod-b': toggleMark(schema.marks.strong), 'Mod-i': toggleMark(schema.marks.em),
  }), keymap(baseKeymap)]});
  sessions.delete(key);
  let active = true, view = null, ackTimer = null, lastSent = 0, lastResync = 0;
  const editor = root.querySelector('#editor');
  const status = root.querySelector('#status');
  const draftButton = root.querySelector('#draft');
  function phase() {
    host.pmSession = session;
    status.textContent = session.phase === 'ready'
      ? `Version ${session.version} · ${session.pending ? 'Saving…' : 'Saved'}`
      : session.phase === 'draft' ? 'Recovered server document. Download your unsaved draft before continuing.'
      : session.phase === 'recovery' ? 'Resynchronizing; unsaved work is preserved.' : 'Connecting…';
    draftButton.hidden = !session.draft;
    if (view) view.setProps({editable: () => session.phase === 'ready'});
  }
  function pump(force = false) {
    if (!active) return;
    if (!session.state) {
      if (force || Date.now() - lastSent > 3000) {
        emit('pm-hello', {instance: session.instance}); lastSent = Date.now();
      }
    } else if (session.needsResync) {
      if (Date.now() - lastResync > 3000) {
        emit('pm-resync', {instance: session.instance}); lastResync = Date.now();
      }
    } else {
      const r = session.request();
      if (r && (force || Date.now() - lastSent > 3000)) {
        emit('pm-submit', r); lastSent = Date.now();
      }
    }
    phase();
  }
  function update(feed) {
    const oldFlight = session.inFlight;
    session.receive(feed);
    if (session.state) {
      if (!view) {
        view = new EditorView(editor, {state: session.state,
          attributes: {'aria-label': 'Collaborative document', role: 'textbox', 'aria-multiline': 'true'},
          dispatchTransaction(tr) {
            session.apply(tr); view.updateState(session.state); pump(!session.inFlight);
          }});
        host.pmView = view;
      } else view.updateState(session.state);
      if (!session.needsResync) {
        clearTimeout(ackTimer);
        ackTimer = setTimeout(() => {
          if (!active) return;
          const ack = session.ack();
          emit('pm-ack', ack);
          // Keep outcomes whose steps have not arrived yet. The server will
          // resend handled outcomes too if this acknowledgement is lost.
          for (const id of ack['outcome-ids']) delete session.outcomes[id];
        }, 100);
      }
    }
    pump(oldFlight !== session.inFlight);
  }
  draftButton.onclick = () => {
    const url = URL.createObjectURL(new Blob([JSON.stringify(session.draft, null, 2)], {type: 'application/json'}));
    const a = document.createElement('a'); a.href = url; a.download = 'prosemirror-draft.json'; a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  };
  const timer = setInterval(() => pump(), 1000);
  update(initialFeed);
  return {
    update,
    dispose() {
      active = false; clearInterval(timer); clearTimeout(ackTimer);
      if (session.pending) emit('pm-phase', {phase: 'unsaved', pending: session.pending});
      sessions.set(key, session);
      view?.destroy(); host.pmView = null;
    },
  };
}
