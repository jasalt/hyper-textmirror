// HTTP driver for a Session: one request at a time, retries with backoff, and
// a periodic check so a missed Hyper notification is repaired.
//
//   GET  endpoint                 boot snapshot
//   GET  endpoint/steps?since=v   catch-up
//   POST endpoint/steps           submit (idempotent by request-id)
//
// Timers and fetch are injected so tests run deterministically.
export const POLL_MS = 10000;
const RETRY_MS = 500;
const MAX_RETRY_MS = 15000;

export function createSync({session, endpoint, changesPath = 'steps', fetch: doFetch = (...a) => globalThis.fetch(...a),
  setTimeout: later = (...a) => globalThis.setTimeout(...a),
  clearTimeout: cancel = (...a) => globalThis.clearTimeout(...a),
  onChange = () => {}, onError = () => {}}) {
  let running = null, again = false, probe = false, stopped = false, timer = null, failures = 0;

  async function call(url, init) {
    const res = await doFetch(url, init);
    if (!res.ok) throw new Error(`HTTP ${res.status} for ${url}`);
    return res.json();
  }

  const pull = async () => session.receive(await call(`${endpoint}/${changesPath}?since=${session.version}`));

  // One unit of work; false when there is nothing to do.
  async function step() {
    if (session.needsBoot) { session.boot(await call(endpoint)); return true; }
    if (session.wanted !== null) { await pull(); return true; }
    const r = session.request();
    if (r) {
      session.outcome(await call(`${endpoint}/${changesPath}`, {method: 'POST',
        headers: {'Content-Type': 'application/json'}, body: JSON.stringify(r)}));
      return true;
    }
    if (probe) { probe = false; await pull(); return true; }
    return false;
  }

  function schedule(ms, {poll = false} = {}) {
    if (stopped) return;
    if (timer) cancel(timer);
    timer = later(() => { timer = null; if (poll) probe = true; kick(); }, ms);
  }

  async function loop() {
    try {
      while (!stopped) {
        again = false;
        const worked = await step();
        failures = 0;
        onChange();
        if (!worked && !again) break;
      }
      schedule(POLL_MS, {poll: true});
    } catch (e) {
      failures++;
      onError(e);
      onChange();
      schedule(Math.min(MAX_RETRY_MS, RETRY_MS * 2 ** (failures - 1)));
    } finally {
      running = null;
    }
  }

  function kick() {
    if (stopped) return;
    if (running) { again = true; return; }
    running = loop();
  }

  return {
    start: kick,
    kick,
    // A Hyper-rendered {epoch version}; stale or duplicate ones do nothing.
    notify(head) { if (head && session.behind(head)) kick(); },
    // Pull now, e.g. when the tab becomes visible or the network returns.
    check() { probe = true; kick(); },
    idle: async () => { while (running) await running; },
    stop() { stopped = true; if (timer) cancel(timer); },
  };
}
