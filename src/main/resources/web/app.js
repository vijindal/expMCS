const SPECIES_COLORS = ['#2563eb', '#d97706', '#059669', '#9333ea', '#dc2626', '#0891b2'];
const $ = id => document.getElementById(id);

let databases = [];          // CEC databases from /api/systems (BCC_A2)
let db = null;               // selected database
let selEls = [];             // selected elements, always in the database's order
let cecInfo = null;          // /api/cec payload for selEls
let cecReq = 0;              // guards against out-of-order /api/cec replies
let state = null;           // last result payload (+ lazily attached blocks: order fields, supercell, xyz, diffraction)
let runEnd = null;          // null while idle/running; 'done' | 'stopped' | 'failed' after a run
let trace = null;            // live energy trace: {temps, nEq, total, xLabel, steps, eq, E[replica][]}
let rep = 0;                 // selected replica index (ascending T)
let sqMode = 'neutron';
let activeJob = null;
let lastInputs = null;
let cache = {};              // `${resultId}:${rep}:${source}` -> block payload
let visibleSp = [];
let rotY = 0.55, rotX = 0.38, dragging = false, lx = 0, ly = 0;
let view = {};
const tVals = { remc_exact: '900, 1273, 1800, 2800', cmc: '1273' };

const BLOCKS = { sro: 'order', mp: 'order', clusters: 'order', struct: 'structure', diff: 'diffraction', curves: null };
const CARD = { sro: 'blk-sro', curves: 'blk-curves', mp: 'blk-mp', clusters: 'blk-clusters', struct: 'blk-struct', diff: 'blk-diff' };

const num = v => (typeof v === 'number' ? v : (v == null ? NaN : Number(v)));
function css(v, f) { return getComputedStyle(document.body).getPropertyValue(v).trim() || f; }
function fmt(v, d = 2) { v = num(v); return Number.isFinite(v) ? v.toFixed(d) : '—'; }
function fmtInt(v) { v = num(v); return Number.isFinite(v) ? Math.round(v).toLocaleString() : '—'; }
function fmtDec(v, d) { v = num(v); return Number.isFinite(v) ? v.toLocaleString(undefined, { minimumFractionDigits: d, maximumFractionDigits: d }) : '—'; }

function fit(canvas) {
  const dpr = window.devicePixelRatio || 1;
  const r = canvas.getBoundingClientRect();
  const w = Math.max(120, Math.round(r.width)), h = Math.max(80, Math.round(r.height));
  if (canvas.width !== w * dpr || canvas.height !== h * dpr) { canvas.width = w * dpr; canvas.height = h * dpr; }
  const ctx = canvas.getContext('2d');
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  return { ctx, w, h };
}

function setBanner(id, text) {
  const el = $(id);
  if (!text) { el.classList.add('hidden'); el.textContent = ''; } else { el.classList.remove('hidden'); el.textContent = text; }
}

// ------------------------------------------------------------------ jobs (SSE)
async function runJob(kind, body, onProgress, onEvent) {
  const res = await fetch('/api/job/start?kind=' + kind, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  const start = await res.json();
  if (!res.ok) throw new Error(start.error || res.statusText);
  const id = start.id;
  return new Promise((resolve, reject) => {
    const es = new EventSource('/api/job/events?id=' + id);
    let settled = false;
    const end = fn => { if (settled) return; settled = true; es.close(); activeJob = null; fn(); };
    activeJob = { id, es, abort: () => end(() => reject(new Error('Cancelled'))) };
    es.onmessage = m => {
      const ev = JSON.parse(m.data);
      if (ev.type === 'progress') onProgress(ev.msg, ev.frac);
      else if (ev.type === 'result') end(() => resolve(ev.data));
      else if (ev.type === 'cancelled') end(() => reject(new Error('Cancelled')));
      else if (ev.type === 'error') end(() => reject(new Error(ev.message)));
      else if (!settled && onEvent) onEvent(ev);
    };
    es.onerror = () => end(() => reject(new Error('Lost connection to the backend.')));
  });
}
function cancelJob() {
  if (!activeJob) return;
  fetch('/api/job/cancel?id=' + activeJob.id, { method: 'POST' }).catch(() => {});
  activeJob.abort();
}
function setBar(frac) {
  const bar = $('runBar');
  if (frac < 0) { bar.classList.add('indet'); bar.style.width = ''; }
  else { bar.classList.remove('indet'); bar.style.width = Math.round(frac * 100) + '%'; }
}
function setRunning(on) {
  const b = $('runBtn');
  b.textContent = on ? 'Stop' : 'Run';
  b.classList.toggle('stop', on); b.classList.toggle('primary', !on);
  $('liveTag').classList.toggle('hidden', !on);
  $('runProg').classList.toggle('hidden', !on);
}

// ------------------------------------------------------------------ inputs
// ------------------------------------------------------------------ system (elements from a CEC database)
const dbName = d => d.elements.join('-');
function setDatabase(id) {
  db = databases.find(d => d.id === id) || databases[0] || null;
  $('dbSelect').value = db ? db.id : '';
  selEls = db ? [...db.elements] : [];
  buildElements();
}
function buildElements() {
  const box = $('elemSel');
  if (!db) { box.innerHTML = ''; $('sysInfo').textContent = 'No CEC database found in the workspace.'; return; }
  box.innerHTML = db.elements.map(e =>
    `<button type="button" class="seg-btn${selEls.includes(e) ? ' active' : ''}" data-el="${e}" aria-pressed="${selEls.includes(e)}">${e}</button>`).join('');
  box.querySelectorAll('[data-el]').forEach(b => b.onclick = () => toggleElement(b.dataset.el));
  $('sysInfo').textContent = `${db.structure} · ${db.model} model · CECs from the ${dbName(db)} database. Pick 2–${db.elements.length} elements.`;
  buildComposition();
}
function toggleElement(el) {
  if (activeJob) return;
  const on = selEls.includes(el);
  if (on && selEls.length <= 2) { $('sysInfo').textContent = 'A system needs at least 2 elements.'; return; }
  const want = on ? selEls.filter(e => e !== el) : [...selEls, el];
  selEls = db.elements.filter(e => want.includes(e));          // keep database order
  clearErrors(); buildElements(); saveInputs();
}
async function loadCec() {
  const my = ++cecReq, els = selEls.join('-');
  cecInfo = null; $('hamInfo').textContent = els ? `${els} · loading…` : ''; renderCec();
  if (!els) return;
  try {
    const res = await fetch(`/api/cec?elements=${encodeURIComponent(els)}&structure=${db.structure}&model=${db.model}`);
    const data = await res.json();
    if (my !== cecReq) return;
    if (!res.ok) throw new Error(data.error || res.statusText);
    cecInfo = data;
    $('hamInfo').innerHTML = `${els} · ${data.terms.length} terms · ${data.extracted ? 'extracted from ' + dbName(db) : 'full database'}`
      + (data.hasTempTerms ? '<span class="tag" title="Some CECs depend on temperature: J(T) = a + b·T">T-dependent</span>' : '');
  } catch (e) {
    if (my !== cecReq) return;
    $('hamInfo').textContent = `${els} · CECs unavailable`;
    setBanner('errorBanner', 'Could not load CECs: ' + e.message);
  }
  renderCec();
}
function renderCec() {
  $('blk-cec').classList.toggle('hidden', !view.cec);
  $('cecBtn').textContent = view.cec ? 'Hide CECs' : 'View CECs';
  if (!view.cec) return;
  if (!cecInfo) { $('cecMeta').textContent = ''; $('cecBody').innerHTML = '<tr><td colspan="4" class="muted">Loading…</td></tr>'; return; }
  $('cecMeta').textContent = `${cecInfo.elements} · ${cecInfo.source} · ${cecInfo.units || 'J/mol'}`;
  // Zero terms are listed too: an explicit 0 from the database, not a missing value.
  $('cecBody').innerHTML = cecInfo.terms.map(t =>
    `<tr><td>${t.name}</td><td class="muted">${t.label || (t.numSites ? t.numSites + '-site' : '')}</td><td class="r">${fmtDec(t.a, 2)}</td><td class="r${num(t.b) ? '' : ' muted'}">${fmtDec(t.b, 4)}</td></tr>`).join('');
}
function setView(k, on) {
  view[k] = on;
  const cb = document.querySelector(`[data-view="${k}"]`); if (cb) cb.checked = on;
  try { localStorage.setItem('expmcs-view', JSON.stringify(view)); } catch { /* storage unavailable */ }
}

function buildComposition() {
  const els = selEls, K = els.length;
  if (!K) { $('compGrid').innerHTML = ''; $('compHint').textContent = ''; return; }
  $('compGrid').innerHTML = els.map((e, i) =>
    `<div><label>${e}</label><input class="ctrl mono" data-i="${i}" ${i === K - 1 ? 'disabled' : ''} value="${(1 / K).toFixed(4)}"></div>`).join('');
  $('compGrid').querySelectorAll('input:not(:disabled)').forEach(inp => inp.addEventListener('input', syncLastComp));
  $('compHint').textContent = `${els[K - 1]} = 1 − Σ others`;
  syncLastComp();
  loadCec();
}
function compValues() {
  const ins = [...$('compGrid').querySelectorAll('input')];
  const xs = ins.slice(0, -1).map(i => Number(i.value));
  const last = 1 - xs.reduce((a, b) => a + b, 0);
  return [...xs, last];
}
function syncLastComp() {
  const ins = [...$('compGrid').querySelectorAll('input')]; if (!ins.length) return;
  const x = compValues(); ins[ins.length - 1].value = Number.isFinite(x[x.length - 1]) ? (+x[x.length - 1].toFixed(6)).toString() : '—';
}
function parseTemps() {
  return $('tInput').value.split(/[\s,;]+/).filter(Boolean).map(Number);
}
function updateSiteInfo() {
  const L = Number($('lInput').value);
  $('siteInfo').textContent = Number.isInteger(L) && L >= 2 ? `${2 * L * L * L} sites` : '';
}
function applyMode() {
  const remc = $('modeSelect').value.startsWith('remc');
  $('tLabel').textContent = remc ? 'TEMPERATURES (K, ≥ 2)' : 'TEMPERATURE (K)';
  $('tInput').value = tVals[remc ? 'remc_exact' : 'cmc'];
}
function clearErrors() {
  setBanner('errorBanner', null);
  document.querySelectorAll('.side .bad').forEach(el => el.classList.remove('bad'));
}
// Returns an error message (and highlights the offending fields) or null.
function checkInputs() {
  const remc = $('modeSelect').value.startsWith('remc');
  const fail = (msg, ...els) => { els.forEach(el => el && el.classList.add('bad')); if (els[0]) els[0].focus(); return msg; };
  if (!db || selEls.length < 2) return fail('Pick at least 2 elements.');
  for (const [id, name, lo, hi, int] of [['lInput', 'L', 2, 12, true], ['eqInput', 'Equilibration sweeps', 10, 5000, true], ['avInput', 'Averaging sweeps', 10, 5000, true]]) {
    const v = Number($(id).value);
    if ($(id).value === '' || !Number.isFinite(v) || v < lo || v > hi || (int && !Number.isInteger(v)))
      return fail(`${name} must be a whole number between ${lo} and ${hi}.`, $(id));
  }
  const seedTxt = $('seedInput').value.trim(), seedV = Number(seedTxt);
  if (seedTxt === '' || !Number.isInteger(seedV) || seedV < 0 || seedV > Number.MAX_SAFE_INTEGER)
    return fail('Seed must be a whole number of at least 0.', $('seedInput'));
  const ts = parseTemps();
  if (!ts.length || ts.some(t => !Number.isFinite(t) || t < 50 || t > 10000)) return fail('Temperatures must be numbers between 50 and 10000 K.', $('tInput'));
  if (new Set(ts).size !== ts.length) return fail('Temperatures must be distinct.', $('tInput'));
  if (remc && ts.length < 2) return fail('REMC needs at least 2 temperatures (use CMC for one).', $('tInput'));
  if (!remc && ts.length !== 1) return fail('CMC takes a single temperature.', $('tInput'));
  const x = compValues();
  if (x.some(v => !Number.isFinite(v) || v < -1e-9 || v > 1)) {
    const ins = [...$('compGrid').querySelectorAll('input')];
    const last = x[x.length - 1];
    return fail(`Mole fractions must be between 0 and 1 and sum to 1 (${ins.length ? $('compGrid').querySelectorAll('label')[ins.length - 1].textContent : 'last'} = ${Number.isFinite(last) ? +last.toFixed(4) : '—'}).`, ...ins.slice(0, -1));
  }
  return null;
}

// ------------------------------------------------------------------ run
async function run() {
  if (activeJob) { cancelJob(); return; }
  clearErrors(); setBanner('warnBanner', null);
  const bad = checkInputs();
  if (bad) { setBanner('errorBanner', bad); $('runStatus').textContent = ''; return; }
  const mode = $('modeSelect').value, ts = parseTemps();
  const body = {
    elements: selEls.join('-'), structure: db.structure, model: db.model,
    mode, composition: compValues().map(v => Math.max(0, v)),
    T: ts[0], L: Number($('lInput').value), seed: Number($('seedInput').value),
    nEquil: Number($('eqInput').value), nAvg: Number($('avInput').value),
  };
  if (mode.startsWith('remc')) body.temperatures = ts;
  lastInputs = body; state = null; trace = null; cache = {}; runEnd = null;
  setRunning(true); setBar(-1);
  $('runStatus').textContent = 'Starting…';
  refreshAll();
  try {
    const data = await runJob('cvcf', body, (msg, frac) => { $('runStatus').textContent = msg; setBar(frac); }, onJobEvent);
    state = data; state.inputs = body;
    if (trace) rep = Math.min(rep, trace.temps.length - 1);
    setBanner('warnBanner', (data.warnings && data.warnings.length) ? data.warnings.join(' · ') : null);
    $('runStatus').textContent = 'Done.'; runEnd = 'done';
  } catch (e) {
    if (e.message === 'Cancelled') { $('runStatus').textContent = 'Stopped.'; runEnd = 'stopped'; }
    else { setBanner('errorBanner', e.message); $('runStatus').textContent = ''; runEnd = 'failed'; }
  } finally {
    setRunning(false);
    refreshAll();
  }
}

function onJobEvent(ev) {
  if (ev.type === 'trace_init') {
    trace = { temps: ev.temps, nEq: ev.nEq, total: ev.total, xLabel: ev.xLabel, steps: [], eq: [], E: ev.temps.map(() => []) };
    const t0 = lastInputs.T;
    rep = ev.temps.reduce((b, t, i) => Math.abs(t - t0) < Math.abs(ev.temps[b] - t0) ? i : b, 0);
    $('repSel').innerHTML = ev.temps.map((t, i) => `<option value="${i}">T = ${fmtInt(t)} K</option>`).join('');
    $('repSel').value = rep;
    $('repSel').classList.toggle('hidden', ev.temps.length < 2);
  } else if (ev.type === 'trace' && trace) {
    for (const [step, eq, es] of ev.pts) {
      trace.steps.push(step); trace.eq.push(eq);
      es.forEach((e, k) => trace.E[k].push(e == null ? NaN : e));
    }
    scheduleDraw();
  }
}

let drawQueued = false;
function scheduleDraw() {
  if (drawQueued) return; drawQueued = true;
  requestAnimationFrame(() => { drawQueued = false; drawTrace(); renderSummary(); });
}

// ------------------------------------------------------------------ trace plot
function drawTrace() {
  const c = $('traceCanvas');
  const { ctx, w, h } = fit(c);
  ctx.clearRect(0, 0, w, h);
  const empty = !trace || !trace.steps.length;
  $('traceEmpty').classList.toggle('hidden', !empty);
  $('traceMeta').textContent = trace ? `E per site (J/mol)${trace.temps.length < 2 ? ` · T = ${fmtInt(trace.temps[0])} K` : ''}` : '';
  if (empty) return;
  const ys = trace.E[rep], xs = trace.steps, total = trace.total, nEq = trace.nEq;
  const fin = ys.filter(Number.isFinite);
  let lo = Math.min(...fin), hi = Math.max(...fin);
  if (lo === hi) { lo -= 1; hi += 1; }
  const pad = (hi - lo) * 0.06; lo -= pad; hi += pad;
  const pL = 64, pR = 16, pT = 12, pB = 34, pw = w - pL - pR, ph = h - pT - pB;
  const X = v => pL + v / total * pw, Y = v => pT + ph - (v - lo) / (hi - lo) * ph;
  const fg = css('--muted', '#9ca3af'), bd = css('--border', '#2c3440');
  ctx.font = '11px monospace';
  ctx.fillStyle = bd; ctx.globalAlpha = 0.35; ctx.fillRect(X(0), pT, X(nEq) - X(0), ph); ctx.globalAlpha = 1;
  const yt = niceTicks(lo, hi, 5), step = yt.length > 1 ? yt[1] - yt[0] : 1;
  const dec = step >= 1 ? 0 : Math.min(4, Math.ceil(-Math.log10(step)));
  for (const v of yt) {
    ctx.strokeStyle = bd; ctx.beginPath(); ctx.moveTo(pL, Y(v)); ctx.lineTo(pL + pw, Y(v)); ctx.stroke();
    ctx.fillStyle = fg; ctx.textAlign = 'right'; ctx.fillText(fmtDec(v, dec), pL - 5, Y(v) + 4);
  }
  for (const v of niceTicks(0, total, 6)) { ctx.fillStyle = fg; ctx.textAlign = 'center'; ctx.fillText(tickLabel(v), X(v), pT + ph + 14); }
  ctx.fillStyle = fg; ctx.textAlign = 'center'; ctx.fillText(trace.xLabel, pL + pw / 2, h - 4);
  ctx.textAlign = 'left'; ctx.fillText('equilibration', X(0) + 6, pT + 11); ctx.fillText('averaging', X(nEq) + 6, pT + 11);
  ctx.strokeStyle = css('--primary', '#14b8a6'); ctx.lineWidth = 1.4; ctx.beginPath();
  let started = false;
  ys.forEach((v, i) => { if (!Number.isFinite(v)) return; const x = X(xs[i]), y = Y(v); if (!started) { ctx.moveTo(x, y); started = true; } else ctx.lineTo(x, y); });
  ctx.stroke(); ctx.lineWidth = 1;
  const m = liveMean();
  if (Number.isFinite(m)) {
    ctx.strokeStyle = css('--cluster', '#d97706'); ctx.setLineDash([4, 4]);
    ctx.beginPath(); ctx.moveTo(X(nEq), Y(m)); ctx.lineTo(pL + pw, Y(m)); ctx.stroke(); ctx.setLineDash([]);
    ctx.fillStyle = css('--cluster', '#d97706'); ctx.textAlign = 'right'; ctx.fillText(`⟨E⟩ = ${tickLabel(m)}`, pL + pw - 4, Y(m) - 5);
  }
}
function liveMean() {
  if (!trace) return NaN;
  let s = 0, n = 0;
  trace.E[rep].forEach((v, i) => { if (!trace.eq[i] && Number.isFinite(v)) { s += v; n++; } });
  return n ? s / n : NaN;
}

// ------------------------------------------------------------------ summary
const MODE_LABEL = { EXACT_T_DEPENDENT: 'REMC', NAIVE_STATIC: 'REMC (static ECI)', CMC: 'CMC' };
function renderSummary() {
  const body = $('summaryBody');
  const row = state && state.series ? state.series[Math.min(rep, state.series.length - 1)] : null;
  let rows;
  if (row) {
    const tau = num(row.tauInt);
    rows = [
      ['H<sub>mix</sub>', fmtDec(row.H, 1), fmtDec(row.stdH, 1), 'J/mol'],
      ['S<sub>mix</sub>', fmtDec(row.S, 3), '', 'J/(mol·K)'],
      ['G<sub>mix</sub>', fmtDec(row.G, 1), '', 'J/mol'],
      ['C<sub>v</sub>', fmtDec(row.Cv, 3), '', 'J/(mol·K)'],
      ['Acceptance', fmtDec(100 * num(row.acceptRate), 1), '', '%'],
      ['τ<sub>int</sub>', fmtDec(tau, 1), '', trace ? trace.xLabel + 's' : 'steps'],
      ['N<sub>eff</sub>', fmtInt(row.nEff), '', 'samples'],
    ];
    if (Number.isFinite(num(state.swapRate))) rows.push(['Swap acceptance', fmtDec(100 * num(state.swapRate), 1), '', '%']);
    const x = state.inputs.composition.map(v => +v.toFixed(3)).join(', ');
    $('summaryMeta').textContent = `${MODE_LABEL[state.mode] || state.mode} · T = ${fmtInt(row.T)} K · x = [${x}] · L = ${state.L} (${state.nSites} sites) · seed ${state.inputs.seed}`;
  } else if (trace && trace.steps.length) {
    const m = liveMean();
    const ended = runEnd === 'stopped' || runEnd === 'failed';
    rows = [[ended ? 'H<sub>mix</sub> (partial ⟨E⟩)' : 'H<sub>mix</sub> (running ⟨E⟩)',
        Number.isFinite(m) ? fmtDec(m, 1) : (ended ? 'no averaging data' : 'equilibrating…'), '', 'J/mol'],
      ['S, G, C<sub>v</sub>, τ<sub>int</sub>', ended ? 'not computed' : 'after run', '', '']];
    $('summaryMeta').textContent = runEnd === 'stopped' ? 'stopped — partial' : runEnd === 'failed' ? 'failed — partial' : 'running';
  } else {
    rows = []; $('summaryMeta').textContent = '';
  }
  body.innerHTML = rows.map(r => `<tr><td>${r[0]}</td><td class="r">${r[1]}</td><td class="r">${r[2]}</td><td class="u">${r[3]}</td></tr>`).join('')
    || '<tr><td colspan="4" class="muted">No result yet.</td></tr>';
}

// ------------------------------------------------------------------ optional blocks
function loadView() {
  try { view = JSON.parse(localStorage.getItem('expmcs-view')) || { sro: true }; } catch { view = { sro: true }; }
  document.querySelectorAll('[data-view]').forEach(cb => { cb.checked = !!view[cb.dataset.view]; });
}
async function fetchBlock(source) {
  const key = `${state.resultId}:${rep}:${source}`;
  if (!cache[key]) {
    const res = await fetch(`/api/result/block?id=${state.resultId}&rep=${rep}&block=${source}`);
    const data = await res.json();
    if (!res.ok) throw new Error(data.error || res.statusText);
    cache[key] = data;
  }
  return cache[key];
}
function setSnapLabels() {
  const row = state && state.series ? state.series[Math.min(rep, state.series.length - 1)] : null;
  const T = row ? `T = ${fmtInt(row.T)} K` : '';
  document.querySelectorAll('.snap').forEach(el => {
    el.textContent = row ? (el.dataset.snap === 'avg' ? `run average · ${T}` : `final configuration · ${T}`) : '';
  });
}
async function updateBlocks() {
  setSnapLabels(); renderCec();
  for (const k of Object.keys(CARD)) $(CARD[k]).classList.toggle('hidden', !view[k]);
  if (!state) { clearBlocks(); return; }
  const myRep = rep, myId = state.resultId;
  for (const k of Object.keys(CARD)) {
    if (!view[k]) continue;
    try {
      const src = BLOCKS[k];
      if (src) {
        const data = await fetchBlock(src);
        if (!state || rep !== myRep || state.resultId !== myId) return;   // superseded
        Object.assign(state, data);
      }
      renderBlock(k);
    } catch (e) { setBanner('errorBanner', e.message); }
  }
}
function clearBlocks() {
  ['sroBody', 'mpBody', 'clusterMeta', 'speciesBar', 'sqCaption', 'shReadout'].forEach(id => { $(id).innerHTML = ''; });
  ['hgCanvas', 'scvCanvas', 'clusterCanvas', 'supercellCanvas', 'sqCanvas', 'powderCanvas'].forEach(id => {
    const c = $(id); c.getContext('2d').clearRect(0, 0, c.width, c.height);
  });
}
function renderBlock(k) {
  if (!state) return;
  const els = state.elements || [];
  if (k === 'sro') {
    const pairs = (state.sro && state.sro['1NN']) || [], K = els.length;
    const mat = Array.from({ length: K }, () => Array(K).fill(null));
    pairs.forEach(p => { mat[p.i][p.j] = mat[p.j][p.i] = p.alpha; });
    $('sroBody').innerHTML = pairs.length
      ? `<table><thead><tr><th></th>${els.map(e => `<th class="r">${e}</th>`).join('')}</tr></thead><tbody>${
        els.map((e, i) => `<tr><td>${e}</td>${els.map((_, j) => `<td class="r">${i === j ? '<span class="muted">—</span>' : (mat[i][j] == null ? '' : (mat[i][j] > 0 ? '+' : '') + fmt(mat[i][j], 3))}</td>`).join('')}</tr>`).join('')}</tbody></table>`
      : '<span class="muted sm-txt">No 1NN SRO data.</span>';
  } else if (k === 'mp') {
    const mp = state.multipointSro || [];
    $('mpBody').innerHTML = mp.length
      ? mp.map(m => `<tr><td>${m.cfName}</td><td class="r">${fmt(m.probability, 5)}</td><td class="r muted">${fmt(m.reference, 5)}</td><td class="r">${m.alpha >= 0 ? '+' : ''}${fmt(m.alpha, 4)}</td></tr>`).join('')
      : '<tr><td colspan="4" class="muted">No multipoint SRO in this dataset.</td></tr>';
  } else if (k === 'clusters') {
    const sel = $('clusterSpSelect'), keys = Object.keys(state.clusters || {}), prev = sel.value;
    sel.innerHTML = keys.map(e => `<option value="${e}">${e}</option>`).join('');
    if (keys.includes(prev)) sel.value = prev;
    drawClusters();
  } else if (k === 'struct') {
    visibleSp = els.map((_, i) => visibleSp[i] !== false);
    buildSpeciesBar(); drawSupercell();
  } else if (k === 'diff') {
    drawDiffraction();
  } else if (k === 'curves') {
    renderCurves();
  }
}
function renderCurves() {
  const ser = (state && state.series) || [];
  $('curvesNote').classList.toggle('hidden', ser.length >= 2);
  if (ser.length < 2) return;
  const Ts = ser.map(s => num(s.T)), col = n => ser.map(s => num(s[n]));
  drawLinePlot($('hgCanvas'), Ts, { label: 'J/mol', series: [{ name: 'H', y: col('H'), color: '#0f766e' }, { name: 'G', y: col('G'), color: '#2563eb' }] });
  drawLinePlot($('scvCanvas'), Ts, { label: 'S  (J/mol·K)', series: [{ name: 'S', y: col('S'), color: '#059669' }] },
    { label: 'Cv  (J/mol·K)', series: [{ name: 'Cv', y: col('Cv'), color: '#d97706' }] });
}
function refreshAll() { drawTrace(); renderSummary(); updateBlocks(); }

// ------------------------------------------------------------------ export
const ts = () => new Date().toISOString().slice(0, 16).replace(/[-:T]/g, '');
function download(name, content, type) {
  if (window.expmcsHost) { window.expmcsHost.saveText(name, content); return; }   // desktop window: native Save dialog
  const a = document.createElement('a');
  a.href = URL.createObjectURL(new Blob([content], { type })); a.download = name; a.click();
}
async function doExport(kind) {
  const none = () => { $('runStatus').textContent = 'Nothing to export yet.'; };
  if (kind === 'png') {
    if (!trace) return none();
    if (window.expmcsHost) { window.expmcsHost.saveDataUrl(`expmcs_trace_${ts()}.png`, $('traceCanvas').toDataURL('image/png')); return; }
    const a = document.createElement('a'); a.href = $('traceCanvas').toDataURL('image/png'); a.download = `expmcs_trace_${ts()}.png`; a.click(); return;
  }
  if (kind === 'trace') {
    if (!trace) return none();
    const head = `step,phase,${trace.temps.map(t => `E_per_site_J_per_mol_T${Math.round(t)}K`).join(',')}`;
    const rows = trace.steps.map((s, i) => `${s},${trace.eq[i] ? 'equil' : 'avg'},${trace.E.map(e => e[i]).join(',')}`);
    return download(`expmcs_trace_${ts()}.csv`, [head, ...rows].join('\n'), 'text/csv');
  }
  if (!state) return none();
  if (kind === 'series') {
    const rows = ['T_K,H_J_per_mol,stdH,S_J_per_mol_K,G_J_per_mol,Cv_J_per_mol_K,accept_rate,tau_int,n_eff',
      ...state.series.map(p => [p.T, p.H, p.stdH, p.S, p.G, p.Cv, p.acceptRate, p.tauInt, p.nEff].map(v => fmt(v, 6)).join(','))];
    return download(`expmcs_series_${ts()}.csv`, rows.join('\n'), 'text/csv');
  }
  if (kind === 'xyz') {
    const data = await fetchBlock('structure');
    return download(`expmcs_structure_T${Math.round(state.series[rep].T)}_${ts()}.xyz`, data.xyz, 'text/plain');
  }
  if (kind === 'json') {
    const out = { inputs: state.inputs, mode: state.mode, elements: state.elements, L: state.L, nSites: state.nSites,
      series: state.series, swapRate: state.swapRate, warnings: state.warnings,
      trace: trace ? { temps: trace.temps, nEq: trace.nEq, steps: trace.steps, phaseIsEquil: trace.eq, E_per_site: trace.E } : null };
    return download(`expmcs_result_${ts()}.json`, JSON.stringify(out, (k, v) => (typeof v === 'number' && !Number.isFinite(v) ? null : v), 1), 'application/json');
  }
}

// ------------------------------------------------------------------ wiring
// ------------------------------------------------------------------ inputs persistence
const INPUTS_KEY = 'expmcs-inputs';
function saveInputs() {
  try {
    const remc = $('modeSelect').value.startsWith('remc');
    localStorage.setItem(INPUTS_KEY, JSON.stringify({
      db: db ? db.id : null, elements: selEls, mode: $('modeSelect').value,
      comp: [...$('compGrid').querySelectorAll('input:not(:disabled)')].map(i => i.value),
      t: { remc_exact: remc ? $('tInput').value : tVals.remc_exact, cmc: remc ? tVals.cmc : $('tInput').value },
      L: $('lInput').value, seed: $('seedInput').value, eq: $('eqInput').value, av: $('avInput').value }));
  } catch { /* storage unavailable: skip */ }
}
function restoreInputs() {
  let p; try { p = JSON.parse(localStorage.getItem(INPUTS_KEY)); } catch { p = null; }
  if (!p || typeof p !== 'object') return;
  if (p.db && databases.some(d => d.id === p.db) && p.db !== (db && db.id)) setDatabase(p.db);
  // Older saves stored a system ID such as "Nb-Ti_BCC_A2_T_CVCF"; take its elements.
  const want = Array.isArray(p.elements) ? p.elements
    : (typeof p.system === 'string' ? p.system.split('_')[0].split('-') : null);
  if (db && want) {
    const els = db.elements.filter(e => want.includes(e));
    if (els.length >= 2 && els.length === new Set(want).size) { selEls = els; buildElements(); }
  }
  const ins = [...$('compGrid').querySelectorAll('input:not(:disabled)')];
  if (Array.isArray(p.comp) && p.comp.length === ins.length) { ins.forEach((el, i) => { el.value = String(p.comp[i]); }); syncLastComp(); }
  if (p.mode === 'remc_exact' || p.mode === 'cmc') $('modeSelect').value = p.mode;
  if (p.t && typeof p.t.remc_exact === 'string') tVals.remc_exact = p.t.remc_exact;
  if (p.t && typeof p.t.cmc === 'string') tVals.cmc = p.t.cmc;
  for (const [id, k] of [['lInput', 'L'], ['seedInput', 'seed'], ['eqInput', 'eq'], ['avInput', 'av']])
    if (typeof p[k] === 'string') $(id).value = p[k];
}

async function init() {
  loadView();
  try {
    const data = await (await fetch('/api/systems')).json();
    databases = data.databases || [];
    $('dbSelect').innerHTML = databases.map(d => `<option value="${d.id}">${dbName(d)} · ${d.structure} database</option>`).join('');
    $('dbSelect').classList.toggle('hidden', databases.length < 2);
  } catch (e) { setBanner('errorBanner', 'Failed to load systems: ' + e.message); }
  const def = databases.find(d => d.id.startsWith('Nb-Ti-V-Zr_'));
  setDatabase(def ? def.id : (databases[0] && databases[0].id));
  restoreInputs(); applyMode(); updateSiteInfo(); wire(); refreshAll(); animate();
}

function wire() {
  $('dbSelect').onchange = () => { if (activeJob) { $('dbSelect').value = db.id; return; } setDatabase($('dbSelect').value); clearErrors(); saveInputs(); };
  $('cecBtn').onclick = () => { setView('cec', !view.cec); renderCec(); };
  document.querySelector('.side').addEventListener('input', clearErrors);
  document.querySelector('.side').addEventListener('change', clearErrors);
  document.querySelector('.side').addEventListener('input', saveInputs);
  document.querySelector('.side').addEventListener('change', saveInputs);
  $('modeSelect').onchange = () => { tVals[tVals._cur || 'remc_exact'] = $('tInput').value; applyMode(); tVals._cur = $('modeSelect').value; };
  tVals._cur = $('modeSelect').value;
  $('tInput').addEventListener('input', () => { tVals[$('modeSelect').value.startsWith('remc') ? 'remc_exact' : 'cmc'] = $('tInput').value; });
  $('lInput').addEventListener('input', updateSiteInfo);
  $('runBtn').onclick = run;
  ['lInput', 'seedInput', 'eqInput', 'avInput', 'tInput'].forEach(id => $(id).addEventListener('keydown', e => { if (e.key === 'Enter') run(); }));
  $('compGrid').addEventListener('keydown', e => { if (e.key === 'Enter') run(); });
  $('repSel').onchange = () => { rep = Number($('repSel').value); drawTrace(); renderSummary(); updateBlocks(); };
  $('clusterSpSelect').onchange = drawClusters;
  $('sqNeutronBtn').onclick = () => { sqMode = 'neutron'; $('sqNeutronBtn').classList.add('active'); $('sqXrayBtn').classList.remove('active'); drawDiffraction(); };
  $('sqXrayBtn').onclick = () => { sqMode = 'xray'; $('sqXrayBtn').classList.add('active'); $('sqNeutronBtn').classList.remove('active'); drawDiffraction(); };

  // menus
  const menus = [['exportBtn', 'exportMenu'], ['viewBtn', 'viewMenu']];
  menus.forEach(([b, m]) => $(b).onclick = e => { e.stopPropagation(); menus.forEach(([, o]) => o !== m && $(o).classList.add('hidden')); $(m).classList.toggle('hidden'); });
  document.addEventListener('click', e => menus.forEach(([, m]) => { if (!$(m).contains(e.target)) $(m).classList.add('hidden'); }));
  $('exportMenu').querySelectorAll('[data-exp]').forEach(b => b.onclick = () => { $('exportMenu').classList.add('hidden'); doExport(b.dataset.exp).catch(e => setBanner('errorBanner', e.message)); });
  document.querySelectorAll('[data-view]').forEach(cb => cb.onchange = () => { view[cb.dataset.view] = cb.checked; localStorage.setItem('expmcs-view', JSON.stringify(view)); updateBlocks(); });

  // 3D rotation
  const sc = $('supercellCanvas');
  sc.addEventListener('pointerdown', e => { dragging = true; lx = e.clientX; ly = e.clientY; $('autoSpin').checked = false; });
  window.addEventListener('pointerup', () => dragging = false);
  window.addEventListener('pointermove', e => { if (!dragging) return; rotY += (e.clientX - lx) * 0.01; rotX += (e.clientY - ly) * 0.01; lx = e.clientX; ly = e.clientY; drawSupercell(); });
  window.addEventListener('resize', () => { drawTrace(); if (state) Object.keys(CARD).forEach(k => view[k] && renderBlock(k)); });
  window.addEventListener('beforeunload', e => { if (activeJob) { e.preventDefault(); e.returnValue = ''; } });
}

function animate() {
  if (state && view.struct && $('autoSpin').checked && !dragging && $('supercellCanvas').offsetParent) { rotY += 0.008; drawSupercell(); }
  requestAnimationFrame(animate);
}

// Heartbeat so the launcher can exit when the UI is closed (fallback path).
setInterval(() => fetch('/api/ping').catch(() => {}), 5000);
fetch('/api/ping').catch(() => {});

function niceTicks(min, max, n = 5) {
  const span = (max - min) || 1, raw = span / n, mag = Math.pow(10, Math.floor(Math.log10(raw))), norm = raw / mag;
  const step = (norm < 1.5 ? 1 : norm < 3 ? 2 : norm < 7 ? 5 : 10) * mag, out = [];
  for (let v = Math.ceil(min / step - 1e-9) * step; v <= max + step * 1e-9; v += step) out.push(+v.toPrecision(12));
  return out;
}
function tickLabel(v) {
  const a = Math.abs(v);
  return a >= 1000 ? Math.round(v).toLocaleString() : (a >= 1 || a === 0 ? +v.toFixed(2) : +v.toPrecision(2)).toString();
}
function colorAt(t) {
  t = Math.max(0, Math.min(1, t));
  return `rgb(${Math.round(15 + 230 * t)},${Math.round(45 + 170 * t)},${Math.round(95 + 40 * (1 - t) - 65 * t * t)})`;
}

function drawDiffraction() {
  const c = $('sqCanvas');
  if (!state || !state.diffraction || !c.offsetParent) return;
  const d = state.diffraction, neutron = sqMode === 'neutron';
  const grid = neutron ? d.h0lNeutron : d.h0lXray;
  const { ctx, w, h } = fit(c);
  ctx.clearRect(0, 0, w, h);
  const N = d.gridN, padL = 44, padB = 34, padR = 62, padT = 10;
  const pw = w - padL - padR, ph = h - padB - padT, cw = pw / N, ch = ph / N;
  let vmax = 1e-9;
  for (let i = 0; i < N; i++) for (let j = 0; j < N; j++) vmax = Math.max(vmax, grid[i][j]);
  for (let i = 0; i < N; i++)
    for (let j = 0; j < N; j++) {
      ctx.fillStyle = colorAt(Math.pow(grid[i][j] / vmax, 0.55));
      ctx.fillRect(padL + i * cw, padT + (N - 1 - j) * ch, cw + 0.6, ch + 0.6);
    }
  const fg = css('--muted', '#6b7280');
  ctx.fillStyle = fg; ctx.strokeStyle = fg; ctx.font = '11px monospace';
  const [lo, hi] = d.hRange;
  for (const v of niceTicks(lo, hi, 6)) {
    const x = padL + (v - lo) / (hi - lo) * pw, y = padT + ph - (v - lo) / (hi - lo) * ph;
    ctx.textAlign = 'center'; ctx.fillText(tickLabel(v), x, h - padB + 13);
    ctx.textAlign = 'right'; ctx.fillText(tickLabel(v), padL - 5, y + 4);
  }
  ctx.textAlign = 'center'; ctx.fillText('h (r.l.u.)', padL + pw / 2, h - 5);
  ctx.save(); ctx.translate(11, padT + ph / 2); ctx.rotate(-Math.PI / 2); ctx.fillText('l (r.l.u.)', 0, 0); ctx.restore();
  const bx = w - padR + 14, bw = 12;
  for (let k = 0; k < ph; k++) { ctx.fillStyle = colorAt(1 - k / ph); ctx.fillRect(bx, padT + k, bw, 1.5); }
  ctx.fillStyle = fg; ctx.textAlign = 'left';
  ctx.fillText(tickLabel(vmax), bx + bw + 3, padT + 8);
  ctx.fillText('0', bx + bw + 3, padT + ph);
  $('sqCaption').textContent = neutron
    ? `Neutron: I(0,0,1) = ${fmt(d.iNeutH, 2)}; off-peak I(0,0,0.5) = ${fmt(d.iNeutOff, 2)}. Colour = diffuse intensity (arb. units, gamma-scaled).`
    : `X-ray: I(0,0,1) = ${fmt(d.iXrayH, 2)}. Colour = diffuse intensity (arb. units, gamma-scaled).`;

  const pc = $('powderCanvas'), pf = fit(pc);
  pf.ctx.clearRect(0, 0, pf.w, pf.h);
  const pArr = neutron ? d.powderNeutron : d.powderXray, laue = neutron ? d.laueNeutron : d.laueXray;
  const ymax = Math.max(laue * 1.6, ...pArr) * 1.05, q = d.q, qmin = q[0], qmax = q[q.length - 1];
  const pL = 48, pB = 34, pT = 22, ppw = pf.w - pL - 14, pph = pf.h - pB - pT, P = pf.ctx;
  const X = v => pL + (v - qmin) / (qmax - qmin) * ppw, Y = v => pT + pph - v / ymax * pph;
  P.font = '11px monospace'; P.fillStyle = fg; P.strokeStyle = css('--border', '#e5e7eb'); P.lineWidth = 1;
  for (const v of niceTicks(0, ymax, 4)) { P.beginPath(); P.moveTo(pL, Y(v)); P.lineTo(pL + ppw, Y(v)); P.stroke(); P.textAlign = 'right'; P.fillText(tickLabel(v), pL - 5, Y(v) + 4); }
  for (const v of niceTicks(qmin, qmax, 6)) { P.textAlign = 'center'; P.fillText(tickLabel(v), X(v), pf.h - pB + 13); }
  P.textAlign = 'center'; P.fillText('q (Å⁻¹)', pL + ppw / 2, pf.h - 5);
  P.save(); P.translate(11, pT + pph / 2); P.rotate(-Math.PI / 2); P.fillText('I(q) (arb. units)', 0, 0); P.restore();
  P.setLineDash([4, 4]); P.strokeStyle = fg; P.beginPath(); P.moveTo(pL, Y(laue)); P.lineTo(pL + ppw, Y(laue)); P.stroke(); P.setLineDash([]);
  P.strokeStyle = css('--primary', '#0f766e'); P.lineWidth = 2; P.beginPath();
  pArr.forEach((v, i) => { const x = X(q[i]), y = Y(v); i ? P.lineTo(x, y) : P.moveTo(x, y); });
  P.stroke(); P.lineWidth = 1;
  legend(P, pL + 8, 10, [{ name: 'Debye I(q) incl. SRO', color: css('--primary', '#0f766e') }, { name: 'Laue (random-alloy) level', color: fg, dash: true }]);

  const els = state.elements || [];
  let rows = '';
  for (let i = 0; i < els.length; i++)
    for (let j = i + 1; j < els.length; j++)
      rows += `<div class="kv-row"><span class="muted" title="Partial structure factor at the B2 superlattice point">S_${els[i]}${els[j]}(0,0,1)</span><span>${fmt(d.sH[i][j], 3)}</span></div>`;
  $('shReadout').innerHTML = rows;
}

function legend(ctx, x, y, items) {
  ctx.font = '11px sans-serif'; ctx.textAlign = 'left';
  let cx = x;
  for (const it of items) {
    ctx.strokeStyle = it.color; ctx.lineWidth = 2; ctx.setLineDash(it.dash ? [4, 3] : []);
    ctx.beginPath(); ctx.moveTo(cx, y); ctx.lineTo(cx + 18, y); ctx.stroke(); ctx.setLineDash([]); ctx.lineWidth = 1;
    ctx.fillStyle = css('--fg', '#1f2937'); ctx.fillText(it.name, cx + 22, y + 4);
    cx += 30 + ctx.measureText(it.name).width;
  }
}

/** left/right: { label, series:[{name,y,color}] }. A right axis keeps S (~10) and Cv (~0.01) both readable. */
function drawLinePlot(canvas, xs, left, right) {
  if (!canvas.offsetParent || xs.length < 2) return;
  const { ctx, w, h } = fit(canvas);
  ctx.clearRect(0, 0, w, h);
  const pL = 64, pR = right ? 64 : 16, pT = 26, pB = 36, pw = w - pL - pR, ph = h - pT - pB;
  const xmin = Math.min(...xs), xmax = Math.max(...xs), X = v => pL + (v - xmin) / ((xmax - xmin) || 1) * pw;
  const fg = css('--muted', '#6b7280'), bd = css('--border', '#e5e7eb');
  const range = ax => {
    const ys = ax.series.flatMap(s => s.y).filter(Number.isFinite);
    let lo = Math.min(...ys), hi = Math.max(...ys);
    if (!ys.length) { lo = 0; hi = 1; }
    if (lo === hi) { lo -= 1; hi += 1; }
    const pad = (hi - lo) * 0.06; return [lo - pad, hi + pad];
  };
  ctx.font = '11px monospace';
  const lr = range(left), rr = right ? range(right) : null;
  const YL = v => pT + ph - (v - lr[0]) / (lr[1] - lr[0]) * ph;
  const YR = v => pT + ph - (v - rr[0]) / (rr[1] - rr[0]) * ph;
  for (const v of niceTicks(lr[0], lr[1], 5)) {
    ctx.strokeStyle = bd; ctx.beginPath(); ctx.moveTo(pL, YL(v)); ctx.lineTo(pL + pw, YL(v)); ctx.stroke();
    ctx.fillStyle = fg; ctx.textAlign = 'right'; ctx.fillText(tickLabel(v), pL - 5, YL(v) + 4);
  }
  if (right) for (const v of niceTicks(rr[0], rr[1], 5)) { ctx.fillStyle = right.series[0].color; ctx.textAlign = 'left'; ctx.fillText(tickLabel(v), pL + pw + 5, YR(v) + 4); }
  for (const v of xs) { ctx.fillStyle = fg; ctx.textAlign = 'center'; ctx.fillText(Math.round(v), X(v), pT + ph + 14); ctx.strokeStyle = fg; ctx.beginPath(); ctx.moveTo(X(v), pT + ph); ctx.lineTo(X(v), pT + ph + 3); ctx.stroke(); }
  ctx.fillStyle = fg; ctx.textAlign = 'center'; ctx.fillText('T (K)', pL + pw / 2, h - 4);
  ctx.save(); ctx.translate(12, pT + ph / 2); ctx.rotate(-Math.PI / 2); ctx.fillText(left.label, 0, 0); ctx.restore();
  if (right) { ctx.save(); ctx.translate(w - 8, pT + ph / 2); ctx.rotate(-Math.PI / 2); ctx.fillText(right.label, 0, 0); ctx.restore(); }
  const draw = (ax, Y) => ax.series.forEach(s => {
    ctx.strokeStyle = s.color; ctx.lineWidth = 2; ctx.beginPath(); let started = false;
    s.y.forEach((yv, i) => { if (!Number.isFinite(yv)) return; const x = X(xs[i]), y = Y(yv); if (!started) { ctx.moveTo(x, y); started = true; } else ctx.lineTo(x, y); });
    ctx.stroke(); ctx.fillStyle = s.color;
    s.y.forEach((yv, i) => { if (Number.isFinite(yv)) { ctx.beginPath(); ctx.arc(X(xs[i]), Y(yv), 3, 0, 7); ctx.fill(); } });
    ctx.lineWidth = 1;
  });
  draw(left, YL);
  if (right) draw(right, YR);
  legend(ctx, pL + 6, 12, [...left.series, ...(right ? right.series : [])].map(s => ({ name: s.name, color: s.color })));
}

function buildSpeciesBar() {
  const bar = $('speciesBar');
  bar.innerHTML = '';
  if (!state || !state.elements) return;
  state.elements.forEach((el, i) => {
    const b = document.createElement('button');
    b.className = 'sp-pill' + (visibleSp[i] ? '' : ' off');
    b.innerHTML = `<span class="sp-dot" style="background:${SPECIES_COLORS[i % SPECIES_COLORS.length]}"></span>${el}`;
    b.onclick = () => { visibleSp[i] = !visibleSp[i]; buildSpeciesBar(); drawSupercell(); };
    bar.appendChild(b);
  });
}

function drawSupercell() {
  const c = $('supercellCanvas');
  if (!state || !state.supercell || !c.offsetParent) return;
  const { ctx, w, h } = fit(c);
  ctx.clearRect(0, 0, w, h);
  const { L, atoms } = state.supercell;
  const mid = (L - 0.5) / 2;
  const cosY = Math.cos(rotY), sinY = Math.sin(rotY), cosX = Math.cos(rotX), sinX = Math.sin(rotX);
  const scale = Math.min(w, h) * 0.62 / Math.max(1, L);
  const proj = atoms.map(a => {
    const x = a[0] - mid, y = a[1] - mid, z = a[2] - mid;
    const x1 = x * cosY + z * sinY, z1 = -x * sinY + z * cosY;
    const y2 = y * cosX - z1 * sinX, z2 = y * sinX + z1 * cosX;
    const persp = (L * 2.2) / (L * 2.2 + z2);
    return { sx: w / 2 + x1 * scale * persp, sy: h / 2 + y2 * scale * persp, z: z2, r: Math.max(2.5, (24 / Math.max(3, L)) * persp), sp: a[3] };
  }).sort((a, b) => b.z - a.z);
  for (const a of proj) {
    if (!visibleSp[a.sp]) continue;
    ctx.beginPath(); ctx.arc(a.sx, a.sy, a.r, 0, Math.PI * 2);
    ctx.fillStyle = SPECIES_COLORS[a.sp % SPECIES_COLORS.length]; ctx.fill();
    ctx.strokeStyle = 'rgba(0,0,0,0.22)'; ctx.lineWidth = 0.6; ctx.stroke();
  }
}

function drawClusters() {
  const c = $('clusterCanvas');
  if (!state || !c.offsetParent) return;
  const { ctx, w, h } = fit(c);
  ctx.clearRect(0, 0, w, h);
  const el = $('clusterSpSelect').value, cl = state.clusters && state.clusters[el];
  if (!cl) { $('clusterMeta').textContent = ''; return; }
  $('clusterMeta').textContent = `${el} atoms=${cl.totalSoluteAtoms} · clusters=${cl.clusterCount} · largest=${cl.largestClusterSize} · ⟨s⟩_w=${fmt(cl.weightAvgClusterSize, 2)} · percolates=${cl.percolates}`;
  const entries = Object.entries(cl.sizeCounts || {}).slice(0, 10);
  if (!entries.length) return;
  const maxV = Math.max(...entries.map(e => e[1])), padL = 24, padB = 20, bw = (w - padL - 10) / entries.length;
  entries.forEach(([sz, cnt], i) => {
    const bh = (cnt / maxV) * (h - padB - 10);
    ctx.fillStyle = css('--primary', '#14b8a6'); ctx.fillRect(padL + i * bw + 3, h - padB - bh, bw - 6, bh);
    ctx.fillStyle = css('--muted', '#9ca3af'); ctx.font = '10.5px monospace'; ctx.textAlign = 'center';
    ctx.fillText(sz, padL + i * bw + bw / 2, h - 7);
  });
}

init();
