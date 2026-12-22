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
  await waitFor(`document.readyState==='complete' && document.querySelectorAll('#elemSel [data-el]').length>0`, 15000, 'database elements loaded');
  const txt = id => ev(`document.getElementById('${id}').textContent`);
  const val = (id, v) => ev(`(()=>{const e=document.getElementById('${id}');e.value='${v}';e.dispatchEvent(new Event('input'));e.dispatchEvent(new Event('change'));})()`);
  const click = id => ev(`document.getElementById('${id}').click()`);
  const hidden = id => ev(`document.getElementById('${id}').classList.contains('hidden')`);
  const picked = () => ev(`[...document.querySelectorAll('#elemSel .seg-btn.active')].map(b=>b.dataset.el).join('-')`);
  // Select exactly these elements: add the wanted ones first so a toggle never drops below 2.
  const pick = async want => {
    for (const add of [true, false])
      await ev(`[...document.querySelectorAll('#elemSel [data-el]')].forEach(b=>{const w=${JSON.stringify(want)}.includes(b.dataset.el), on=b.classList.contains('active'); if(${add} ? (w&&!on) : (!w&&on)) b.click();})`);
  };

  check('page loads with the database elements + composition grid',
    (await picked()) === 'Nb-Ti-V-Zr' && (await ev(`document.querySelectorAll('#compGrid input').length`)) === 4, await picked());
  check('old tabs/drawer/maps absent', !(await ev(`!!document.querySelector('.tab, #drawer, [data-tab]')`)));
  check('empty hint shown before first run', !(await hidden('traceEmpty')));
  await waitFor(`/51 terms/.test(document.getElementById('hamInfo').textContent)`, 10000, 'quaternary CEC summary');
  check('full database CECs summarised', /full database/.test(await txt('hamInfo')), await txt('hamInfo'));

  // ---- system selection: a subsystem's CECs come from the database ----
  await pick(['Nb', 'Ti']);
  check('picking Nb + Ti gives a binary composition grid', (await picked()) === 'Nb-Ti'
    && (await ev(`[...document.querySelectorAll('#compGrid label')].map(l=>l.textContent).join('-')`)) === 'Nb-Ti');
  await waitFor(`/4 terms/.test(document.getElementById('hamInfo').textContent)`, 10000, 'binary CEC summary');
  check('binary CECs extracted from the database', /extracted from Nb-Ti-V-Zr/.test(await txt('hamInfo')), await txt('hamInfo'));
  await ev(`document.querySelector('#elemSel [data-el=Ti]').click()`);
  check('cannot drop below 2 elements', (await picked()) === 'Nb-Ti' && /at least 2/.test(await txt('sysInfo')));
  await click('cecBtn');
  await waitFor(`document.querySelectorAll('#cecBody tr').length===4`, 10000, 'CEC table');
  check('CEC view lists the 4 binary terms with their source', !(await hidden('blk-cec')) && /\[Nb-Ti\]/.test(await txt('cecMeta'))
    && /6,240\.00/.test(await txt('cecBody')), await txt('cecMeta'));
  await click('cecBtn');
  check('CEC view hides again', await hidden('blk-cec'));

  // ---- validation ----
  await val('tInput', '1000'); await val('modeSelect', 'remc_exact');
  await click('runBtn'); await sleep(250);
  check('REMC with one temperature is rejected', /at least 2/.test(await txt('errorBanner')));
  await val('tInput', '800, 800'); await click('runBtn'); await sleep(250);
  check('duplicate temperatures are rejected', /distinct/.test(await txt('errorBanner')));
  await val('tInput', '1000');
  for (const bad of ['', '-5', '4.5']) {
    await val('seedInput', bad); await click('runBtn'); await sleep(250);
    check(`seed "${bad}" is rejected`, /Seed must be/.test(await txt('errorBanner')) && (await ev(`document.getElementById('seedInput').classList.contains('bad')`)));
  }
  await val('seedInput', '42');
  await val('modeSelect', 'cmc'); await val('lInput', '99'); await click('runBtn'); await sleep(250);
  check('L out of range is rejected', /L must be a whole number between/.test(await txt('errorBanner')));
  await val('lInput', '4');
  await ev(`document.querySelector('#compGrid input').value='0.8'; document.querySelector('#compGrid input').dispatchEvent(new Event('input'));`);
  check('last composition is derived', (await ev(`document.querySelector('#compGrid input:disabled').value`)) === '0.2');
  await ev(`document.querySelector('#compGrid input').value='1.5'; document.querySelector('#compGrid input').dispatchEvent(new Event('input'));`);
  await click('runBtn'); await sleep(250);
  check('bad composition is rejected', /Mole fractions/.test(await txt('errorBanner')));
  check('error banner sits in the input column', await ev(`!!document.querySelector('.side #errorBanner')`));
  check('offending composition field is highlighted', (await ev(`document.querySelectorAll('#compGrid input.bad').length`)) >= 1);
  await ev(`document.querySelector('#compGrid input').value='0.5'; document.querySelector('#compGrid input').dispatchEvent(new Event('input', {bubbles:true}));`);
  check('editing an input clears the error and highlight', (await hidden('errorBanner')) && (await ev(`document.querySelectorAll('.side .bad').length`)) === 0);

  // ---- live trace + Stop (long REMC) ----
  await val('modeSelect', 'remc_exact'); await val('tInput', '800, 1000, 1400'); await val('lInput', '6'); await val('eqInput', '2000'); await val('avInput', '2000');
  await click('runBtn');
  await waitFor(`!document.getElementById('traceEmpty').offsetParent`, 30000, 'live trace appears');
  check('live trace appears while running', true);
  check('live tag + Stop shown while running', !(await hidden('liveTag')) && (await txt('runBtn')) === 'Stop');
  check('replica selector lists 3 temperatures', (await ev(`document.querySelectorAll('#repSel option').length`)) === 3);
  const t0 = Date.now(); await click('runBtn');
  await waitFor(`document.getElementById('runStatus').textContent==='Stopped.'`, 3000, 'Stopped.');
  check('Stop answers within 3 s', true, (Date.now() - t0) + ' ms');
  check('Run restored after Stop', (await txt('runBtn')) === 'Run');
  check('Summary marks the stopped run as partial', /partial/.test(await txt('summaryMeta')) && /not computed/.test(await txt('summaryBody')), await txt('summaryMeta'));

  // ---- full small REMC run ----
  await val('lInput', '4'); await val('eqInput', '40'); await val('avInput', '80'); await click('runBtn');
  await waitFor(`document.getElementById('runStatus').textContent==='Done.'`, 120000, 'run done');
  check('summary has values after run', /H.*mix/.test(await txt('summaryBody')) && /J\/mol/.test(await txt('summaryBody')));
  const m1 = await txt('summaryMeta');
  await ev(`(()=>{const s=document.getElementById('repSel');s.value='2';s.dispatchEvent(new Event('change'));})()`); await sleep(300);
  check('replica selector changes the summary', (await txt('summaryMeta')) !== m1, (await txt('summaryMeta')).slice(0, 40));

  // ---- View menu: optional blocks after the run ----
  await click('viewBtn');
  for (const k of ['sro', 'curves', 'mp', 'clusters', 'struct', 'diff'])
    await ev(`(()=>{const c=document.querySelector('[data-view=${k}]'); if(!c.checked){c.checked=true;c.dispatchEvent(new Event('change'));}})()`);
  await waitFor(`document.getElementById('sroBody').textContent.includes('Nb')`, 15000, '1NN SRO table');
  check('SRO table rendered from lazy block', true);
  await waitFor(`document.querySelectorAll('#shReadout .kv-row').length>0`, 20000, 'diffraction block');
  check('diffraction block rendered (lazy)', true);
  check('3D species bar rendered', (await ev(`document.querySelectorAll('#speciesBar .sp-pill').length`)) >= 2);
  const snapT = async id => ev(`document.querySelector('#${id} .snap').textContent`);
  check('SRO block labelled as run average with T', /^run average · T = 1,400 K/.test(await snapT('blk-sro')), await snapT('blk-sro'));
  check('multipoint SRO labelled as run average', /^run average · T = /.test(await snapT('blk-mp')));
  for (const id of ['blk-clusters', 'blk-struct', 'blk-diff'])
    check(id + ' labelled as final configuration with T', /^final configuration · T = 1,400 K/.test(await snapT(id)), await snapT(id));
  check('properties-vs-T has no "needs REMC" note', await hidden('curvesNote'));
  await ev(`document.querySelector('[data-view=diff]').click()`); await sleep(100);
  check('unticking a block hides it', await hidden('blk-diff'));

  // ---- CMC full run ----
  await val('modeSelect', 'cmc'); await val('tInput', '1000'); await click('runBtn');
  await waitFor(`document.getElementById('runStatus').textContent==='Done.'`, 60000, 'cmc done');
  await sleep(800);   // blocks render right after the status line
  check('CMC summary + hidden replica selector', /H.*mix/.test(await txt('summaryBody')) && (await hidden('repSel')));
  check('curves note shown for CMC', !(await hidden('curvesNote')));
  for (const e of ['trace', 'series', 'json', 'xyz', 'png']) { await click('exportBtn'); await ev(`document.querySelector('[data-exp=${e}]').click()`); await sleep(150); }
  check('exports raise no error', await hidden('errorBanner'));

  // ---- inputs survive a reload ----
  await ev(`(()=>{const set=(id,v)=>{const e=document.getElementById(id);e.value=v;e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));};
    set('modeSelect','cmc'); set('tInput','777'); set('lInput','5'); set('seedInput','9'); set('eqInput','33'); set('avInput','44');
    const c=document.querySelector('#compGrid input'); c.value='0.3'; c.dispatchEvent(new Event('input',{bubbles:true}));})()`);
  await send('Page.reload'); await sleep(500);
  await waitFor(`document.readyState==='complete' && document.getElementById('lInput').value==='5'`, 10000, 'inputs restored after reload');
  const restored = await ev(`JSON.stringify({sys:[...document.querySelectorAll('#elemSel .seg-btn.active')].map(b=>b.dataset.el).join('-'), mode:document.getElementById('modeSelect').value,
    t:document.getElementById('tInput').value, L:document.getElementById('lInput').value, seed:document.getElementById('seedInput').value,
    eq:document.getElementById('eqInput').value, av:document.getElementById('avInput').value,
    x0:document.querySelector('#compGrid input').value, xl:document.querySelector('#compGrid input:disabled').value})`);
  const r = JSON.parse(restored);
  check('inputs restored after reload', r.sys === 'Nb-Ti' && r.mode === 'cmc' && r.t === '777' && r.L === '5' && r.seed === '9'
    && r.eq === '33' && r.av === '44' && r.x0 === '0.3' && r.xl === '0.7', restored);
  check('site count follows restored L', /250 sites/.test(await txt('siteInfo')));

  check('no JS/console errors', errors.length === 0, errors.join(' | '));
} catch (e) { console.log('ERROR ' + e.message); failed++; if (errors.length) console.log(errors.join('\n')); }
finally { try { ws?.close(); } catch {} proc.kill(); }
console.log(failed ? `RESULT: FAIL (${failed})` : 'RESULT: PASS');
process.exit(failed ? 1 : 0);
