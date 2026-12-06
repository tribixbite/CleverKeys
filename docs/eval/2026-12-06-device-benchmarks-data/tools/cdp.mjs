// cdp.mjs PORT list | create URL | close ID | activate ID | eval ID EXPR
// Minimal Chrome DevTools client for the benchmark page (reads only; never writes the field).
const [port, cmd, a1, a2] = process.argv.slice(2);
const base = `http://127.0.0.1:${port}`;
async function call(wsUrl, method, params = {}) {
  const ws = new WebSocket(wsUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  const res = await new Promise((r) => {
    ws.onmessage = (m) => { const d = JSON.parse(m.data); if (d.id === 1) r(d); };
    ws.send(JSON.stringify({ id: 1, method, params }));
  });
  ws.close();
  return res;
}
const list = async () => (await (await fetch(`${base}/json/list`)).json());
const ver = await (await fetch(`${base}/json/version`)).json();
if (cmd === 'list') for (const t of await list()) console.log(t.id, t.type, t.url.slice(0, 70));
else if (cmd === 'create') console.log((await call(ver.webSocketDebuggerUrl, 'Target.createTarget', { url: a1 })).result.targetId);
else if (cmd === 'close') console.log(JSON.stringify(await call(ver.webSocketDebuggerUrl, 'Target.closeTarget', { targetId: a1 })));
else if (cmd === 'activate') console.log(JSON.stringify(await call(ver.webSocketDebuggerUrl, 'Target.activateTarget', { targetId: a1 })));
else if (cmd === 'eval') {
  const t = (await list()).find((x) => x.id === a1);
  const r = await call(t.webSocketDebuggerUrl, 'Runtime.evaluate', { expression: a2, returnByValue: true });
  const v = r.result?.result?.value;
  console.log(typeof v === 'string' ? v : JSON.stringify(v));
}
