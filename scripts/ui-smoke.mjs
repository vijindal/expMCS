// Automated UI smoke test: drives the real page in headless Edge/Chrome over the DevTools
// protocol (no screenshots). Usage: node scripts/ui-smoke.mjs [baseUrl]   (server must be running)
// Needs Node >= 22 (global WebSocket/fetch) and an Edge or Chrome install.
import { spawn } from 'node:child_process';
import { existsSync, mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const BASE = process.argv[2] || 'http://127.0.0.1:8765/';
const candidates = [
  process.env.BROWSER,
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  '/usr/bin/google-chrome', '/usr/bin/chromium', '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
].filter(Boolean);
const exe = candidates.find(existsSync);
if (!exe) { console.error('No Edge/Chrome found (set BROWSER=...)'); process.exit(2); }

const port = 9300 + Math.floor(Math.random() * 400);
const proc = spawn(exe, ['--headless=new', `--remote-debugging-port=${port}`, `--user-data-dir=${mkdtempSync(join(tmpdir(), 'expmcs-ui-'))}`,
  '--no-first-run', '--window-size=1280,900', 'about:blank'], { stdio: 'ignore' });
const sleep = ms => new Promise(r => setTimeout(r, ms));
let ws, id = 0; const pending = new Map(); const errors = [];

async function connect() {
  for (let i = 0; i < 50; i++) {
    try {
      const tabs = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
      const t = tabs.find(x => x.type === 'page');
      if (t) { ws = new WebSocket(t.webSocketDebuggerUrl); await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; }); return; }
    } catch { /* browser still starting */ }
    await sleep(200);
  }
  throw new Error('could not attach to browser');
}
const send = (method, params = {}) => new Promise(res => { const i = ++id; pending.set(i, res); ws.send(JSON.stringify({ id: i, method, params })); });
const ev = async expr => { const r = await send('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true }); if (r.result?.exceptionDetails) throw new Error(r.result.exceptionDetails.text + ' ' + (r.result.exceptionDetails.exception?.description || '')); return r.result?.result?.value; };
const waitFor = async (expr, ms = 20000, what = expr) => { const t0 = Date.now(); while (Date.now() - t0 < ms) { if (await ev(expr)) return Date.now() - t0; await sleep(100); } throw new Error('timeout waiting for: ' + what); };

let failed = 0;
const check = (name, ok, extra = '') => { console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`); if (!ok) failed++; };

try {
  await connect();
  ws.onmessage = m => {
    const d = JSON.parse(m.data);
    if (d.id && pending.has(d.id)) { pending.get(d.id)(d); pending.delete(d.id); }
    else if (d.method === 'Runtime.exceptionThrown') errors.push(d.params.exceptionDetails.exception?.description || d.params.exceptionDetails.text);
    else if (d.method === 'Runtime.consoleAPICalled' && d.params.type === 'error') errors.push('console.error: ' + d.params.args.map(a => a.value ?? a.description).join(' '));
    else if (d.method === 'Log.entryAdded' && d.params.entry.level === 'error') errors.push('log: ' + d.params.entry.text + ' ' + (d.params.entry.url || ''));
  };
  await send('Runtime.enable'); await send('Log.enable'); await send('Page.enable');
  await send('Page.navigate', { url: BASE });
  await waitFor(`document.readyState==='complete' && document.querySelectorAll('#systemSelect option').length>0`, 15000, 'systems loaded');
  check('page loads and systems list populated', true, (await ev(`document.querySelectorAll('#systemSelect option').length`)) + ' systems');
  check('maps tab removed', !(await ev(`!!document.querySelector('[data-tab=maps]') || !!document.getElementById('runMapBtn')`)));

  // ---- validation ----
  await ev(`document.getElementById('drawerBtn').click(); document.getElementById('tInput').value='-5'; document.getElementById('runBtn').click();`);
  await sleep(300);
  check('invalid T shows an error, no job started', /T must be between/.test(await ev(`document.getElementById('errorBanner').textContent`)));
  await ev(`document.getElementById('tInput').value='1273'`);

  // ---- run + progress + Stop ----
  await ev(`document.getElementById('runBtn').click()`);
  await waitFor(`/sweep|round|Building|Preparing/.test(document.getElementById('runStatus').textContent)`, 20000, 'progress text');
  check('progress text appears', true, await ev(`document.getElementById('runStatus').textContent`));
  check('button becomes Stop', (await ev(`document.getElementById('runBtn').textContent`)) === 'Stop');
  const t0 = Date.now(); await ev(`document.getElementById('runBtn').click()`);
  await waitFor(`document.getElementById('runStatus').textContent==='Stopped.'`, 3000, 'Stopped.');
  check('Stop answers within 3 s', true, (Date.now() - t0) + ' ms');
  check('Run button restored after Stop', (await ev(`document.getElementById('runBtn').textContent`)) === 'Run & Visualize');

  // ---- full small run ----
  await ev(`document.getElementById('modeSelect').value='cmc'; document.getElementById('eqInput').value='20'; document.getElementById('avInput').value='40'; document.getElementById('runBtn').click()`);
  await waitFor(`/^Done/.test(document.getElementById('runStatus').textContent)`, 90000, 'run done');
  check('run completes and KPIs populate', (await ev(`document.getElementById('kpiE').textContent`)).includes('J/mol'), await ev(`document.getElementById('kpiE').textContent`));
  for (const tab of ['diffraction', 'curves', 'order']) {
    await ev(`document.querySelector('[data-tab=${tab}]').click()`); await sleep(250);
    check(`tab ${tab} renders`, await ev(`!document.getElementById('tab-${tab}').classList.contains('hidden')`));
  }
  await ev(`document.getElementById('exportCsvBtn').click()`); await sleep(200);
  check('CSV export gives feedback', /Saved|Nothing|No /.test(await ev(`document.getElementById('toast').textContent`)), await ev(`document.getElementById('toast').textContent`));
  const wasDark = await ev(`document.body.classList.contains('dark')`);
  await ev(`document.getElementById('themeBtn').click()`); await sleep(200);
  check('theme toggles and persists', (await ev(`localStorage.getItem('expmcs-theme')`)) === (wasDark ? 'light' : 'dark')
    && (await ev(`document.body.classList.contains('dark')`)) === !wasDark);

  // ---- unsupported file ----
  await ev(`(async()=>{const dt=new DataTransfer();dt.items.add(new File(['x'],'a.pdf',{type:'application/pdf'}));window.dispatchEvent(new DragEvent('drop',{dataTransfer:dt,bubbles:true,cancelable:true}));})()`);
  await sleep(400);
  check('unsupported file shows a message', /Unsupported file/.test(await ev(`document.getElementById('errorBanner').textContent`)));

  check('no JS/console errors', errors.length === 0, errors.join(' | '));
} catch (e) { console.log('ERROR ' + e.message); failed++; if (errors.length) console.log(errors.join('\n')); }
finally { try { ws?.close(); } catch {} proc.kill(); }
console.log(failed ? `RESULT: FAIL (${failed})` : 'RESULT: PASS');
process.exit(failed ? 1 : 0);
