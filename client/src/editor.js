import {EditorView} from 'prosemirror-view';
import {Fragment, Slice} from 'prosemirror-model';
import {fileDrops} from './uploads.js';
import {keymap} from 'prosemirror-keymap';
import {baseKeymap, toggleMark} from 'prosemirror-commands';
import {undo, redo} from 'prosemirror-history';
import {Session} from './protocol.js';
import {createSync} from './sync.js';
import {schema} from './schema.js';
import {cursorPlugin, cursorKey, remotePositions, createCursorSender} from './cursors.js';
import 'prosemirror-view/style/prosemirror.css';

// Sessions outlive a remount of the same element (Hyper morphs), so unsent
// work and undo history survive re-renders.
const sessions = new Map();

function newSession(schema, plugins) {
  return new Session({schema, plugins: [...plugins, cursorPlugin(), keymap({
    'Mod-z': undo, 'Mod-y': redo, 'Shift-Mod-z': redo,
    'Mod-b': toggleMark(schema.marks.strong), 'Mod-i': toggleMark(schema.marks.em),
  }), keymap(baseKeymap)]});
}

// `head` is the Hyper-rendered {epoch version} notification; documents and
// steps travel over `endpoint` (see sync.js).
export function mount(root, host, endpoint, head, cursors, options = {}) {
  const key = `${host.id}|${endpoint}`;
  const session = sessions.get(key) || newSession(options.schema || schema, options.plugins || []);
  sessions.delete(key);
  let view = null;
  const editor = root.querySelector('#editor');
  const status = root.querySelector('#status');
  const draftButton = root.querySelector('#draft');
  let offline = false;
  let peers = cursors;
  let sender, drops;
  const originalApply = session.apply.bind(session);
  session.apply = tr => {
    drops?.map(pos => tr.mapping.map(pos));
    return originalApply(tr);
  };
  function decorate() {
    if (!session.state || !view) return;
    // Keep the last decorations (mapped by the plugin) until caught up.
    if (peers?.epoch === session.epoch && peers.version !== session.version) return;
    session.apply(session.state.tr.setMeta(cursorKey, remotePositions(session, peers)));
    view.updateState(session.state);
  }

  function render() {
    host.pmSession = session;
    if (session.state) {
      if (!view) {
        view = new EditorView(editor, {state: session.state,
          attributes: {'aria-label': 'Collaborative document', role: 'textbox', 'aria-multiline': 'true'},
          dispatchTransaction(tr) {
            session.apply(tr); view.updateState(session.state);
            if (tr.docChanged) sync.kick();
            sender?.kick();
            render();
          },
          handleDOMEvents: {focus: () => { sender?.kick(); return false; },
            blur: () => { sender?.kick(); return false; }}});
        host.pmView = view;
        drops = fileDrops(editor, {
          ready: () => session.phase === 'ready', epoch: () => session.epoch,
          position: event => view.posAtCoords({left: event.clientX, top: event.clientY})?.pos,
          insert(pos, files) {
            const schema = view.state.schema;
            const nodes = files.map(file => file.image
              ? schema.nodes.image.create({src: file.url, alt: file.name})
              : schema.text(file.name, [schema.marks.link.create({href: file.url})]));
            view.dispatch(view.state.tr.replaceRange(pos, pos, new Slice(Fragment.fromArray(nodes), 0, 0)).scrollIntoView());
            view.focus();
          },
        });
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
    onChange() { offline = false; render(); decorate(); sender?.kick(); },
    onError(e) { offline = true; console.warn('pm sync', e); }});

  draftButton.onclick = () => {
    const url = URL.createObjectURL(new Blob([JSON.stringify(session.draft, null, 2)], {type: 'application/json'}));
    const a = document.createElement('a'); a.href = url; a.download = 'prosemirror-draft.json'; a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  };
  sender = createCursorSender({session,endpoint,focused:()=>!!view?.hasFocus() && document.visibilityState === 'visible'});
  const onVisible = () => { if (document.visibilityState === 'visible') sync.check(); sender.kick(); };
  const onLeave = () => sender.stop();
  window.addEventListener('pagehide', onLeave);
  const onOnline = () => sync.check();
  document.addEventListener('visibilitychange', onVisible);
  window.addEventListener('online', onOnline);

  render();
  sync.start();
  sync.notify(head);
  return {
    update(next, nextPeers) { peers = nextPeers; sync.notify(next); if (peers) sync.notify(peers); decorate(); },
    dispose() {
      sync.stop();
      sender.stop();
      drops?.dispose();
      session.apply = originalApply;
      window.removeEventListener('pagehide', onLeave);
      document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('online', onOnline);
      sessions.set(key, session);
      view?.destroy(); host.pmView = null;
    },
  };
}
