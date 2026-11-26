import {EditorState, Compartment} from '@codemirror/state';
import {EditorView, keymap, lineNumbers, drawSelection} from '@codemirror/view';
import {history, historyKeymap, defaultKeymap, indentWithTab} from '@codemirror/commands';
import {markdown} from '@codemirror/lang-markdown';
import {Session} from './protocol.js';
import {fileDrops, markdownFile} from '../uploads.js';
import {createSync} from '../sync.js';
import {cursorField, remoteCursorEffect, remotePositions, createCursorSender} from './cursors.js';

const sessions = new Map();
const editability = new Compartment();
const theme = EditorView.theme({
  '&': {minHeight: '18rem', backgroundColor: 'white', border: '1px solid #a7bac4'},
  '.cm-content': {padding: '1rem', fontFamily: 'monospace'},
  '.cm-remote-caret': {position: 'relative', borderLeft: '2px solid var(--cursor-color)', pointerEvents: 'none'},
  '.cm-remote-label': {position: 'absolute', bottom: '100%', left: '-2px', whiteSpace: 'nowrap',
    backgroundColor: 'var(--cursor-color)', color: 'white', font: '11px/1.4 system-ui', padding: '1px 5px'},
  '.cm-remote-selection': {backgroundColor: 'color-mix(in srgb, var(--cursor-color) 22%, transparent)'},
});
function newSession() {
  return new Session({extensions: [history(), keymap.of([...defaultKeymap, ...historyKeymap, indentWithTab]),
    markdown(), lineNumbers(), drawSelection(), EditorView.lineWrapping, cursorField, theme,
    editability.of([EditorState.readOnly.of(false), EditorView.editable.of(true)])]});
}
export function mount(root, host, endpoint, head, cursors, options = {}) {
  const key = `${host.id}|${endpoint}`, session = sessions.get(key) || newSession();
  sessions.delete(key);
  let view = null, offline = false, peers = cursors, sender, drops;
  const status = root.querySelector('#status'), draft = root.querySelector('#draft');
  // Apply transactions to an existing view, rather than replacing its DOM/plugins
  // on every remote update (selection, composition and undo remain client-owned).
  const originalApply = session.apply.bind(session);
  session.apply = tr => {
    drops?.map(pos => tr.changes.mapPos(pos, 1));
    originalApply(tr);
    if (view && view.state === tr.startState) view.update([tr]);
  };
  function decorate() {
    if (!view || !session.state) return;
    if (peers?.epoch === session.epoch && peers.version !== session.version) return;
    session.apply(session.state.update({effects: remoteCursorEffect.of(remotePositions(session, peers))}));
  }
  function render() {
    host.cmSession = session;
    if (session.state) {
      if (!view) {
        view = new EditorView({state: session.state, parent: root.querySelector('#editor'), root: root.getRootNode(),
          dispatchTransactions(transactions) {
            for (const tr of transactions) session.apply(tr);
            if (transactions.some(tr => tr.docChanged)) sync.kick();
            sender?.kick(); render();
          }});
        host.cmView = view;
        drops = fileDrops(view.dom, {
          ready: () => session.phase === 'ready', epoch: () => session.epoch,
          position: event => view.posAtCoords({x: event.clientX, y: event.clientY}),
          insert(pos, files) {
            view.dispatch({changes: {from: pos, insert: files.map(markdownFile).join('\n')},
              scrollIntoView: true});
            view.focus();
          },
        });
      } else if (view.state !== session.state) view.setState(session.state);
      view.contentDOM.setAttribute('aria-label', 'Collaborative Markdown');
      const readOnly = session.phase !== 'ready';
      if (view.state.readOnly !== readOnly) session.apply(session.state.update({
        effects: editability.reconfigure([EditorState.readOnly.of(readOnly), EditorView.editable.of(!readOnly)]),
      }));
    }
    status.textContent = session.phase === 'ready'
      ? `Version ${session.version} · ${session.pending ? 'Saving…' : 'Saved'}${offline ? ' · offline, retrying' : ''} · Preview shows accepted server text`
      : session.phase === 'draft' ? 'Recovered server document. Download your unsaved draft before continuing.'
      : session.phase === 'recovery' ? 'Resynchronizing; unsaved work is preserved.' : 'Connecting…';
    draft.hidden = !session.draft;
    options.onChange?.(view, session);
  }
  const sync = createSync({session, endpoint, changesPath: 'updates',
    onChange() { offline = false; render(); decorate(); sender?.kick(); },
    onError(e) { offline = true; console.warn('markdown sync', e); }});
  sender = createCursorSender({session, endpoint,
    focused: () => !!view?.hasFocus && document.visibilityState === 'visible'});
  const focus = () => sender.kick();
  root.addEventListener('focusin', focus); root.addEventListener('focusout', focus);
  const visible = () => { if (document.visibilityState === 'visible') sync.check(); sender.kick(); };
  const online = () => sync.check(), leave = () => sender.stop();
  document.addEventListener('visibilitychange', visible);
  window.addEventListener('online', online); window.addEventListener('pagehide', leave);
  draft.onclick = () => {
    const url = URL.createObjectURL(new Blob([session.draft.text], {type: 'text/markdown'}));
    const a = document.createElement('a'); a.href = url; a.download = 'markdown-draft.md'; a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  };
  render(); sync.start(); sync.notify(head);
  return {
    update(next, nextPeers) { peers = nextPeers; sync.notify(next); if (peers) sync.notify(peers); decorate(); },
    dispose() {
      sync.stop(); sender.stop(); drops?.dispose(); session.apply = originalApply;
      root.removeEventListener('focusin', focus); root.removeEventListener('focusout', focus);
      document.removeEventListener('visibilitychange', visible);
      window.removeEventListener('online', online); window.removeEventListener('pagehide', leave);
      sessions.set(key, session); view?.destroy(); host.cmView = null;
    },
  };
}
