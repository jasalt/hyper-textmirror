// Latest-value-wins, one cursor request at a time. Never retry an old position.
export function createCursorSender({session,endpoint,focused,payload:makePayload,fetch:send=(...a)=>globalThis.fetch(...a),
  setTimeout:later=globalThis.setTimeout,clearTimeout:cancel=globalThis.clearTimeout,
  setInterval:repeat=globalThis.setInterval,clearInterval:cancelRepeat=globalThis.clearInterval}) {
  let timer=null, busy=false, dirty=false, stopped=false, last='', lastSent=0;
  function kick() { dirty=true; if(!stopped && !timer) timer=later(flush,80); }
  async function flush() {
    timer=null;
    if(stopped || busy) return;
    const payload=focused() ? makePayload(session) : {instance:session.instance,hidden:true};
    if(!payload) return;
    const json=JSON.stringify(payload);
    if(json===last && Date.now()-lastSent<9000) {dirty=false; return;}
    busy=true; dirty=false;
    try {
      const r=await send(`${endpoint}/cursors`,{method:'POST',headers:{'Content-Type':'application/json'},body:json});
      if(r.ok) {last=json;lastSent=Date.now();}
    } catch (_) { /* next movement or heartbeat sends fresh positions */ }
    finally {busy=false; if(dirty) kick();}
  }
  const heartbeat=repeat(kick,10000);
  return {kick,stop(){if(stopped) return; stopped=true;cancelRepeat(heartbeat);cancel(timer);
    // Best effort removal; TTL handles crashes and failed unload requests.
    send(`${endpoint}/cursors`,{method:'POST',headers:{'Content-Type':'application/json'},
      body:JSON.stringify({instance:session.instance,hidden:true}),keepalive:true}).catch(()=>{});
  }};
}
