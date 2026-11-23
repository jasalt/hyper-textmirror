import {EditorView} from 'prosemirror-view';
import {keymap} from 'prosemirror-keymap';
import {baseKeymap, toggleMark} from 'prosemirror-commands';
import {undo, redo} from 'prosemirror-history';
import {Session} from './protocol.js';
import {createSync} from './sync.js';
import {schema} from './schema.js';
import 'prosemirror-view/style/prosemirror.css';

// Sessions outlive a remount of the same element (Hyper morphs), so unsent
// work and undo history survive re-renders.
const sessions = new Map();

function newSession() {
  return new Session({plugins: [keymap({
    'Mod-z': undo, 'Mod-y': redo, 'Shift-Mod-z': redo,
    'Mod-b': toggleMark(schema.marks.strong), 'Mod-i': toggleMark(schema.marks.em),
  }), keymap(baseKeymap)]});
}

// `head` is the Hyper-rendered {epoch version} notification; documents and
// steps travel over `endpoint` (see sync.js).
export function mount(root, host, endpoint, head) {
  const key = `${host.id}|${endpoint}`;
  const session = sessions.get(key) || newSession();
  sessions.delete(key);
  let view = null;
  const editor = root.querySelector('#editor');
  const status = root.querySelector('#status');
  const draftButton = root.querySelector('#draft');
  let offline = false;

  function render() {
    host.pmSession = session;
    if (session.state) {
      if (!view) {
        view = new EditorView(editor, {state: session.state,
          attributes: {'aria-label': 'Collaborative document', role: 'textbox', 'aria-multiline': 'true'},
          dispatchTransaction(tr) {
            session.apply(tr); view.updateState(session.state);
            if (tr.docChanged) sync.kick();
            render();
          }});
        host.pmView = view;
      } else if (view.state !== session.state) view.updateState(session.state);
      view.setProps({editable: () => session.phase === 'ready'});
    }
    status.textContent = session.phase === 'ready'
      ? `Version ${session.version} · ${session.pending ? 'Saving…' : 'Saved'}${offline ? ' · offline, retrying' : ''}`
      : session.phase === 'draft' ? 'Recovered server document. Download your unsaved draft before continuing.'
      : session.phase === 'recovery' ? 'Resynchronizing; unsaved work is preserved.' : 'Connecting…';
    draftButton.hidden = !session.draft;
  }

  const sync = createSync({session, endpoint,
    onChange() { offline = false; render(); },
    onError(e) { offline = true; console.warn('pm sync', e); }});

  draftButton.onclick = () => {
    const url = URL.createObjectURL(new Blob([JSON.stringify(session.draft, null, 2)], {type: 'application/json'}));
    const a = document.createElement('a'); a.href = url; a.download = 'prosemirror-draft.json'; a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  };
  const onVisible = () => { if (document.visibilityState === 'visible') sync.check(); };
  const onOnline = () => sync.check();
  document.addEventListener('visibilitychange', onVisible);
  window.addEventListener('online', onOnline);

  render();
  sync.start();
  sync.notify(head);
  return {
    update(next) { sync.notify(next); },
    dispose() {
      sync.stop();
      document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('online', onOnline);
      sessions.set(key, session);
      view?.destroy(); host.pmView = null;
    },
  };
}
