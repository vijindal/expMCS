const SPECIES_COLORS = ['#2563eb', '#d97706', '#059669', '#9333ea', '#dc2626', '#0891b2'];

let systems = [];
let state = null;
let sqMode = 'neutron';
let srcMode = 'cvcf';
let uploadedCec = null;
let uploadedVij = null;
let visibleSp = [];
let rotY = 0.55, rotX = 0.38, dragging = false, lx = 0, ly = 0;

const $ = id => document.getElementById(id);

function css(v, f) {
  return getComputedStyle(document.body).getPropertyValue(v).trim() || f;
}

function fit(canvas) {
  const dpr = window.devicePixelRatio || 1;
  const r = canvas.getBoundingClientRect();
  const w = Math.max(120, Math.round(r.width));
  const h = Math.max(80, Math.round(r.height));
  if (canvas.width !== w * dpr || canvas.height !== h * dpr) {
    canvas.width = w * dpr; canvas.height = h * dpr;
  }
  const ctx = canvas.getContext('2d');
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  return { ctx, w, h };
}

function fmt(v, d = 2) {
  return (v === null || v === undefined || Number.isNaN(v)) ? '—' : Number(v).toFixed(d);
}

function setBanner(id, text) {
  const el = $(id);
  if (!text) { el.classList.add('hidden'); el.textContent = ''; }
  else { el.classList.remove('hidden'); el.textContent = text; }
}

async function init() {
  try {
    const res = await fetch('/api/systems');
    const data = await res.json();
    systems = data.cvcfSystems || [];
    const sel = $('systemSelect');
    sel.innerHTML = systems.map(s => `<option value="${s.id}">${s.elements} · ${s.structure} (${s.numComp}c)</option>`).join('');
    const def = systems.find(s => s.id.startsWith('Nb-Ti-V-Zr_'));
    if (def) sel.value = def.id;
    updateTempBadge();
  } catch (e) {
    setBanner('errorBanner', 'Failed to load systems: ' + e.message);
  }
  wireEvents();
  animate();
}

function updateTempBadge() {
  const s = systems.find(x => x.id === $('systemSelect').value);
  const b = $('tempBadge');
  if (s && s.hasTempTerms) { b.textContent = 'b ≠ 0 (T-dep)'; b.classList.remove('hidden'); }
  else { b.classList.add('hidden'); }
}

function wireEvents() {
  $('systemSelect').onchange = () => { updateTempBadge(); setBanner('errorBanner', null); };
  $('openBtn').onclick = () => $('fileInput').click();
  const applyTheme = dark => {
    document.body.classList.toggle('dark', dark);
    $('themeBtn').textContent = dark ? 'Light' : 'Dark';
    renderAll();
  };
  const saved = localStorage.getItem('expmcs-theme');
  applyTheme(saved ? saved === 'dark' : window.matchMedia('(prefers-color-scheme: dark)').matches);
  $('themeBtn').onclick = () => {
    const dark = !document.body.classList.contains('dark');
    localStorage.setItem('expmcs-theme', dark ? 'dark' : 'light');
    applyTheme(dark);
  };
  window.addEventListener('beforeunload', e => { if (activeJob) { e.preventDefault(); e.returnValue = ''; } });
  $('drawerBtn').onclick = () => $('drawer').classList.toggle('hidden');
  $('closeDrawerBtn').onclick = () => $('drawer').classList.add('hidden');

  let cvcfVals = null;
  $('srcCvcf').onclick = () => {
    srcMode = 'cvcf';
    if (cvcfVals) { ['lInput', 'tInput', 'eqInput', 'avInput'].forEach(id => $(id).value = cvcfVals[id]); cvcfVals = null; }
    $('srcCvcf').classList.add('active'); $('srcVij').classList.remove('active');
    $('cvcfFields').classList.remove('hidden'); $('vijFields').classList.add('hidden');
  };
  $('srcVij').onclick = () => {
    srcMode = 'vij';
    $('srcVij').classList.add('active'); $('srcCvcf').classList.remove('active');
    $('vijFields').classList.remove('hidden'); $('cvcfFields').classList.add('hidden');
    if (!cvcfVals) {
      cvcfVals = {}; ['lInput', 'tInput', 'eqInput', 'avInput'].forEach(id => cvcfVals[id] = $(id).value);
      $('lInput').value = Math.max(5, Number($('lInput').value) || 6);
      $('tInput').value = 800; $('eqInput').value = 600; $('avInput').value = 400;
    }
    const sys = systems.find(x => x.id === $('systemSelect').value);
    if (sys && $('vijElements').dataset.touched !== '1') $('vijElements').value = sys.elements.split('-').join(',');
  };
  $('modeSelect').onchange = () => {
    $('kappaWrap').classList.toggle('hidden', $('modeSelect').value !== 'vcsgc');
  };
  $('vijElements').addEventListener('input', () => { $('vijElements').dataset.touched = '1'; });
  $('vijFileInput').onchange = async e => {
    const f = e.target.files[0];
    if (f) { uploadedVij = await f.text(); $('runStatus').textContent = `Loaded ${f.name}`; }
  };

  $('runBtn').onclick = runSimulation;
  ['lInput', 'tInput', 'eqInput', 'avInput', 'kappaInput', 'vijElements'].forEach(id =>
    $(id).addEventListener('keydown', e => { if (e.key === 'Enter') runSimulation(); }));
  $('clusterSpSelect').onchange = drawClusters;

  $('sqNeutronBtn').onclick = () => {
    sqMode = 'neutron';
    $('sqNeutronBtn').classList.add('active'); $('sqXrayBtn').classList.remove('active');
    drawDiffraction();
  };
  $('sqXrayBtn').onclick = () => {
    sqMode = 'xray';
    $('sqXrayBtn').classList.add('active'); $('sqNeutronBtn').classList.remove('active');
    drawDiffraction();
  };

  document.querySelectorAll('.tab').forEach(btn => {
    btn.onclick = () => {
      document.querySelectorAll('.tab').forEach(b => b.classList.remove('active'));
      btn.classList.add('active');
      document.querySelectorAll('.panel').forEach(p => p.classList.add('hidden'));
      $('tab-' + btn.dataset.tab).classList.remove('hidden');
      renderAll();
    };
  });

  // File drop & open
  $('fileInput').onchange = e => e.target.files[0] && handleFile(e.target.files[0]);
  window.addEventListener('dragover', e => { e.preventDefault(); $('dropOverlay').classList.remove('hidden'); });
  window.addEventListener('dragleave', e => { if (e.relatedTarget === null) $('dropOverlay').classList.add('hidden'); });
  window.addEventListener('drop', e => {
    e.preventDefault(); $('dropOverlay').classList.add('hidden');
    if (e.dataTransfer.files[0]) handleFile(e.dataTransfer.files[0]);
  });

  // Exports
  $('exportCsvBtn').onclick = exportCsv;
  $('exportXyzBtn').onclick = exportXyz;
  $('exportPngBtn').onclick = exportPng;

  // 3D rotation
  const sc = $('supercellCanvas');
  sc.addEventListener('pointerdown', e => { dragging = true; lx = e.clientX; ly = e.clientY; $('autoSpin').checked = false; });
  window.addEventListener('pointerup', () => dragging = false);
  window.addEventListener('pointermove', e => {
    if (!dragging) return;
    rotY += (e.clientX - lx) * 0.01;
    rotX += (e.clientY - ly) * 0.01;
    lx = e.clientX; ly = e.clientY;
    drawSupercell();
  });
  window.addEventListener('resize', renderAll);
}

async function handleFile(file) {
  const txt = await file.text();
  setBanner('errorBanner', null);
  try {
    if (file.name.endsWith('.xyz')) {
      loadXyzSnapshot(txt, file.name);
    } else if (file.name.endsWith('.txt')) {
      uploadedVij = txt;
      $('srcVij').click();
      $('drawer').classList.remove('hidden');
      $('runStatus').textContent = `Loaded V_ij file: ${file.name}. Click Run & Visualize.`;
    } else if (!file.name.endsWith('.json')) {
      setBanner('errorBanner', `Unsupported file "${file.name}". Use a result .json, .xyz snapshot, CEC hamiltonian.json, or V_ij .txt.`);
    } else if (file.name.endsWith('.json')) {
      const obj = JSON.parse(txt);
      if (obj.cecTerms) {
        uploadedCec = obj;
        $('drawer').classList.remove('hidden');
        $('runStatus').textContent = `Loaded inline CEC (${obj.elements}). Click Run & Visualize.`;
      } else if (obj.supercell || obj.sro || obj.series) {
        applyPayload(obj);
      } else {
        setBanner('errorBanner', 'Unrecognized JSON format.');
      }
    }
  } catch (e) {
    setBanner('errorBanner', `Could not read "${file.name}": ${e.message}`);
  }
}

function loadXyzSnapshot(text, name) {
  const lines = text.trim().split(/\r?\n/);
  const N = parseInt(lines[0], 10);
  const atoms = [], elems = [];
  let maxX = 1;
  for (let i = 2; i < Math.min(lines.length, 2 + N); i++) {
    const p = lines[i].trim().split(/\s+/);
    if (p.length < 4) continue;
    let si = elems.indexOf(p[0]);
    if (si < 0) { si = elems.length; elems.push(p[0]); }
    const x = parseFloat(p[1]), y = parseFloat(p[2]), z = parseFloat(p[3]);
    maxX = Math.max(maxX, x, y, z);
    atoms.push([x, y, z, si]);
  }
  const scale = maxX > 12 ? 3.2 : 1.0;
  applyPayload({
    mode: 'XYZ Snapshot',
    elements: elems,
    T: NaN, L: Math.round(maxX / scale),
    kpi: {}, b2Lro: [], sro: {}, multipointSro: [], clusters: {}, series: [], warnings: [`Loaded ${name} (${atoms.length} atoms)`],
    supercell: { L: Math.max(1, maxX / scale), elements: elems, atoms: atoms.map(a => [a[0]/scale, a[1]/scale, a[2]/scale, a[3]]) },
    xyz: text
  });
}

// ---- async jobs: live progress over SSE, cancellable ----
let activeJob = null;

/** Start a backend job; resolves with the result payload, rejects on error/cancel. */
async function runJob(kind, body, onProgress) {
  const res = await fetch('/api/job/start?kind=' + kind, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  const start = await res.json();
  if (!res.ok) throw new Error(start.error || res.statusText);
  const id = start.id;
  return new Promise((resolve, reject) => {
    const es = new EventSource('/api/job/events?id=' + id);
    let settled = false;
    const end = fn => { if (settled) return; settled = true; es.close(); activeJob = null; fn(); };
    // Stop answers immediately in the UI; the backend stops at its next checkpoint.
    activeJob = { id, es, abort: () => end(() => reject(new Error('Cancelled'))) };
    es.onmessage = m => {
      const ev = JSON.parse(m.data);
      if (ev.type === 'progress') onProgress(ev.msg, ev.frac);
      else if (ev.type === 'result') end(() => resolve(ev.data));
      else if (ev.type === 'cancelled') end(() => reject(new Error('Cancelled')));
      else if (ev.type === 'error') end(() => reject(new Error(ev.message)));
    };
    es.onerror = () => end(() => reject(new Error('Lost connection to the backend.')));
  });
}

function cancelJob() {
  if (!activeJob) return;
  fetch('/api/job/cancel?id=' + activeJob.id, { method: 'POST' }).catch(() => {});
  activeJob.abort();
}

function setBar(barId, frac) {
  const bar = $(barId);
  if (frac < 0) { bar.classList.add('indet'); bar.style.width = ''; }
  else { bar.classList.remove('indet'); bar.style.width = Math.round(frac * 100) + '%'; }
}

function setRunning(btn, running, idleLabel) {
  btn.textContent = running ? 'Stop' : idleLabel;
  btn.classList.toggle('stop', running);
  btn.classList.toggle('primary', !running);
}

function checkInputs() {
  const rng = [['lInput', 'L', 2, 12], ['tInput', 'T', 50, 10000], ['eqInput', 'Equilibration sweeps', 10, 5000], ['avInput', 'Averaging sweeps', 10, 5000]];
  for (const [id, name, lo, hi] of rng) {
    const v = Number($(id).value);
    if (!Number.isFinite(v) || $(id).value === '' || v < lo || v > hi) return `${name} must be between ${lo} and ${hi}.`;
  }
  return null;
}

async function runSimulation() {
  if (activeJob) { cancelJob(); return; }
  setBanner('errorBanner', null);
  const bad = checkInputs();
  if (bad) { setBanner('errorBanner', bad); $('runStatus').textContent = 'Fix the inputs and run again.'; return; }
  setRunning($('runBtn'), true, 'Run & Visualize');
  $('runBtn').disabled = false;
  $('runProg').classList.remove('hidden');
  setBar('runBar', -1);
  $('runStatus').textContent = 'Starting…';
  try {
    let kind = 'cvcf';
    let body;
    if (srcMode === 'vij') {
      if (!uploadedVij) throw new Error('Select a BraWl *_V_ijs.txt file first.');
      kind = 'vij';
      const elems = $('vijElements').value.split(',').map(s => s.trim()).filter(Boolean);
      body = {
        vijText: uploadedVij, elements: elems, numComp: elems.length, nShells: 6,
        L: Number($('lInput').value), T: Number($('tInput').value),
        nEquil: Number($('eqInput').value), nAvg: Number($('avInput').value)
      };
    } else {
      body = {
        systemId: $('systemSelect').value,
        inlineCec: uploadedCec,
        mode: $('modeSelect').value,
        tempPolicy: $('policySelect').value,
        kappa: Number($('kappaInput').value),
        L: Number($('lInput').value),
        T: Number($('tInput').value),
        nEquil: Number($('eqInput').value),
        nAvg: Number($('avInput').value)
      };
    }
    const data = await runJob(kind, body, (msg, frac) => {
      $('runStatus').textContent = msg; setBar('runBar', frac);
    });
    applyPayload(data);
    $('runStatus').textContent = `Done (${data.mode}, T=${fmt(data.T, 0)} K).`;
  } catch (e) {
    if (e.message === 'Cancelled') { $('runStatus').textContent = 'Stopped.'; }
    else { setBanner('errorBanner', e.message); $('runStatus').textContent = 'Error: ' + e.message; }
  } finally {
    setRunning($('runBtn'), false, 'Run & Visualize');
    $('runProg').classList.add('hidden');
  }
}

function applyPayload(data) {
  state = data;
  visibleSp = (data.elements || []).map(() => true);
  $('emptyState').classList.add('hidden');
  $('content').classList.remove('hidden');
  setBanner('warnBanner', (data.warnings && data.warnings.length) ? data.warnings.join(' · ') : null);

  const k = data.kpi || {};
  $('kpiE').textContent = Number.isFinite(k.enthalpy) ? `${Math.round(k.enthalpy).toLocaleString()} J/mol` : '—';
  $('kpiESub').textContent = Number.isFinite(k.stdEnthalpy) ? `σ = ±${fmt(k.stdEnthalpy, 1)} J/mol` : (data.mode || '');
  if (Number.isFinite(k.entropy)) {
    $('kpiS').textContent = `S = ${fmt(k.entropy, 3)}`;
    $('kpiSSub').textContent = 'J/(mol·K)' + (Number.isFinite(k.gibbsEnergy) ? ` · G = ${Math.round(k.gibbsEnergy).toLocaleString()} J/mol` : '');
  } else if (data.b2Lro && data.b2Lro.length) {
    const maxEta = Math.max(...data.b2Lro);
    $('kpiS').textContent = `η_max = ${fmt(maxEta, 3)}`;
    $('kpiSSub').textContent = data.elements.map((e, i) => `${e} ${fmt(data.b2Lro[i], 2)}`).join(' · ');
  } else {
    $('kpiS').textContent = '—'; $('kpiSSub').textContent = '';
  }

  const s1 = data.sro && data.sro['1NN'];
  if (s1 && s1.length) {
    const strong = [...s1].sort((a, b) => Math.abs(b.alpha) - Math.abs(a.alpha))[0];
    $('kpiA').textContent = `${data.elements[strong.i]}–${data.elements[strong.j]}: ${strong.alpha >= 0 ? '+' : ''}${fmt(strong.alpha, 3)}`;
    $('kpiASub').textContent = strong.alpha < 0 ? 'Ordering tendency' : 'Clustering tendency';
  } else {
    $('kpiA').textContent = '—'; $('kpiASub').textContent = '';
  }

  const clKeys = Object.keys(data.clusters || {});
  const sel = $('clusterSpSelect');
  sel.innerHTML = clKeys.map(el => `<option value="${el}">${el}</option>`).join('');
  if (clKeys.length) {
    const c0 = data.clusters[clKeys[0]];
    $('kpiP').textContent = c0.percolates ? 'Percolates' : 'Finite';
    $('kpiPSub').textContent = `⟨s⟩_w = ${fmt(c0.weightAvgClusterSize, 1)}${Number.isFinite(k.tauInt) ? ' · τ=' + fmt(k.tauInt, 1) : ''}`;
  } else {
    $('kpiP').textContent = Number.isFinite(k.tauInt) ? `τ = ${fmt(k.tauInt, 1)}` : '—';
    $('kpiPSub').textContent = Number.isFinite(k.swapRate) ? `Swap ${(100 * k.swapRate).toFixed(1)}%` : '';
  }

  // Species pills
  buildSpeciesBar();

  // Multipoint table
  const mp = data.multipointSro || [];
  $('mpBody').innerHTML = mp.length
    ? mp.map(m => `<tr><td>${m.cfName}</td><td class="r">${fmt(m.probability, 5)}</td><td class="r muted">${fmt(m.reference, 5)}</td><td class="r" style="color:${m.alpha < 0 ? 'var(--order)' : 'var(--cluster)'}">${m.alpha >= 0 ? '+' : ''}${fmt(m.alpha, 4)}</td></tr>`).join('')
    : '<tr><td colspan="4" class="muted">No C-matrix multipoint SRO in this dataset.</td></tr>';

  // Series table
  const ser = data.series || [];
  $('swapMeta').textContent = Number.isFinite(k.swapRate) ? `REMC swap rate: ${(100 * k.swapRate).toFixed(1)}%` : '';
  $('seriesBody').innerHTML = ser.length
    ? ser.map(pt => `<tr><td>${fmt(pt.T, 0)}</td><td class="r">${fmt(pt.H, 1)}</td><td class="r">${fmt(pt.S, 3)}</td><td class="r">${fmt(pt.G, 1)}</td><td class="r">${fmt(pt.Cv, 2)}</td><td class="r">${fmt(pt.acceptRate * 100, 1)}%</td></tr>`).join('')
    : '<tr><td colspan="6" class="muted">Run REMC to populate temperature-scan series.</td></tr>';

  renderAll();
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
  const all = document.createElement('button');
  all.className = 'sp-pill'; all.textContent = 'All'; all.style.marginLeft = 'auto';
  all.onclick = () => { visibleSp = state.elements.map(() => true); buildSpeciesBar(); drawSupercell(); };
  bar.appendChild(all);
}

function drawSupercell() {
  const c = $('supercellCanvas');
  if (!state || !state.supercell || !c.offsetParent) return;
  const { ctx, w, h } = fit(c);
  ctx.clearRect(0, 0, w, h);
  const { L, atoms } = state.supercell;
  const mid = (L - 0.5) / 2;
  const cosY = Math.cos(rotY), sinY = Math.sin(rotY);
  const cosX = Math.cos(rotX), sinX = Math.sin(rotX);
  const scale = Math.min(w, h) * 0.62 / Math.max(1, L);

  const proj = atoms.map(a => {
    const x = a[0] - mid, y = a[1] - mid, z = a[2] - mid;
    const x1 = x * cosY + z * sinY, z1 = -x * sinY + z * cosY;
    const y2 = y * cosX - z1 * sinX, z2 = y * sinX + z1 * cosX;
    const persp = (L * 2.2) / (L * 2.2 + z2);
    return { sx: w/2 + x1 * scale * persp, sy: h/2 + y2 * scale * persp, z: z2, r: Math.max(2.5, (24 / Math.max(3, L)) * persp), sp: a[3] };
  }).sort((a, b) => b.z - a.z);

  for (const a of proj) {
    if (!visibleSp[a.sp]) continue;
    ctx.beginPath();
    ctx.arc(a.sx, a.sy, a.r, 0, Math.PI * 2);
    ctx.fillStyle = SPECIES_COLORS[a.sp % SPECIES_COLORS.length];
    ctx.fill();
    ctx.strokeStyle = 'rgba(0,0,0,0.22)'; ctx.lineWidth = 0.6; ctx.stroke();
  }
}

function drawSro() {
  const c = $('sroCanvas');
  if (!state || !c.offsetParent) return;
  const { ctx, w, h } = fit(c);
  ctx.clearRect(0, 0, w, h);
  const els = state.elements || [], K = els.length;
  const pairs = state.sro && state.sro['1NN'];
  if (!pairs || !pairs.length) {
    ctx.fillStyle = css('--muted', '#6b7280'); ctx.font = '12px sans-serif';
    ctx.fillText('No 1NN SRO data', 16, 30); return;
  }
  const mat = Array.from({ length: K }, () => Array(K).fill(0));
  let maxAbs = 0.25;
  for (const p of pairs) { mat[p.i][p.j] = mat[p.j][p.i] = p.alpha; maxAbs = Math.max(maxAbs, Math.abs(p.alpha)); }
  const padL = 32, padT = 22, cw = (w - padL - 10) / K, ch = (h - padT - 10) / K;
  ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
  for (let i = 0; i < K; i++) {
    ctx.fillStyle = css('--muted', '#6b7280'); ctx.font = '12px sans-serif';
    ctx.fillText(els[i], padL + i * cw + cw/2, 11);
    ctx.fillText(els[i], 14, padT + i * ch + ch/2);
    for (let j = 0; j < K; j++) {
      const v = mat[i][j], t = Math.min(1, Math.abs(v) / maxAbs);
      ctx.fillStyle = v < 0 ? `rgba(15,118,110,${0.12 + 0.78*t})` : v > 0 ? `rgba(217,119,6,${0.12 + 0.78*t})` : 'rgba(148,163,184,0.12)';
      ctx.fillRect(padL + j*cw + 1, padT + i*ch + 1, cw - 2, ch - 2);
      ctx.fillStyle = t > 0.55 ? '#fff' : css('--fg', '#1f2937');
      ctx.font = '11px monospace';
      ctx.fillText(i === j ? '—' : (v > 0 ? '+' : '') + v.toFixed(2), padL + j*cw + cw/2, padT + i*ch + ch/2);
    }
  }
}

function drawClusters() {
  const c = $('clusterCanvas');
  if (!state || !c.offsetParent) return;
  const { ctx, w, h } = fit(c);
  ctx.clearRect(0, 0, w, h);
  const el = $('clusterSpSelect').value;
  const cl = state.clusters && state.clusters[el];
  if (!cl) { $('clusterMeta').textContent = ''; return; }
  $('clusterMeta').textContent = `${el} atoms=${cl.totalSoluteAtoms} (of all sites) · clusters=${cl.clusterCount} · largest=${cl.largestClusterSize} · ⟨s⟩_w=${fmt(cl.weightAvgClusterSize, 2)} · percolates=${cl.percolates}`;
  const entries = Object.entries(cl.sizeCounts || {}).slice(0, 10);
  if (!entries.length) return;
  const maxV = Math.max(...entries.map(e => e[1]));
  const padL = 24, padB = 20, bw = (w - padL - 10) / entries.length;
  entries.forEach(([sz, cnt], i) => {
    const bh = (cnt / maxV) * (h - padB - 10);
    ctx.fillStyle = css('--primary', '#0f766e');
    ctx.fillRect(padL + i*bw + 3, h - padB - bh, bw - 6, bh);
    ctx.fillStyle = css('--muted', '#6b7280'); ctx.font = '10.5px monospace'; ctx.textAlign = 'center';
    ctx.fillText(sz, padL + i*bw + bw/2, h - 7);
  });
}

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

function renderAll() {
  if (!state) return;
  drawSupercell(); drawSro(); drawClusters(); drawDiffraction();
  const ser = state.series || [];
  if (ser.length >= 2) {
    const Ts = ser.map(s => s.T);
    drawLinePlot($('hgCanvas'), Ts, { label: 'J/mol', series: [{ name: 'H (enthalpy)', y: ser.map(s => s.H), color: '#0f766e' }, { name: 'G (Gibbs energy)', y: ser.map(s => s.G), color: '#2563eb' }] });
    drawLinePlot($('scvCanvas'), Ts, { label: 'S  (J/mol·K)', series: [{ name: 'S (entropy)', y: ser.map(s => s.S), color: '#059669' }] },
      { label: 'Cv  (J/mol·K)', series: [{ name: 'Cv (heat capacity)', y: ser.map(s => s.Cv), color: '#d97706' }] });
  }
}

function toast(msg) {
  const t = $('toast'); t.textContent = msg; t.classList.remove('hidden');
  clearTimeout(toast._t); toast._t = setTimeout(() => t.classList.add('hidden'), 2500);
}

function download(name, content, type) {
  const a = document.createElement('a');
  a.href = URL.createObjectURL(new Blob([content], { type }));
  a.download = name; a.click();
  toast(`Saved ${name}`);
}

function activeTab() { return document.querySelector('.tab.active').dataset.tab; }
const ts = () => new Date().toISOString().slice(0, 16).replace(/[-:T]/g, '');

function exportCsv() {
  if (!state) return toast('Nothing to export yet — run a simulation or open a file.');
  const tab = activeTab(), els = state.elements || [];
  let rows, name;
  if (tab === 'curves') {
    if (!(state.series && state.series.length)) return toast('No temperature series in this result (use a replica-exchange run).');
    rows = ['T_K,H_J_per_mol,S_J_per_mol_K,G_J_per_mol,Cv_J_per_mol_K,accept_rate',
      ...state.series.map(p => [p.T, p.H, p.S, p.G, p.Cv, p.acceptRate].map(v => fmt(v, 6)).join(','))];
    name = 'curves';
  } else if (tab === 'diffraction') {
    const d = state.diffraction; if (!d) return toast('No diffraction data in this result.');
    rows = ['q_inv_A,I_neutron,I_xray', ...d.q.map((q, i) => [q, d.powderNeutron[i], d.powderXray[i]].map(v => fmt(v, 6)).join(','))];
    name = 'powder_Iq';
  } else {
    const pairs = (state.sro && state.sro['1NN']) || [];
    rows = ['type,name,probability,reference,alpha',
      ...pairs.map(p => `pair_1NN,${els[p.i]}-${els[p.j]},,,${fmt(p.alpha, 6)}`),
      ...(state.multipointSro || []).map(m => `multipoint,${m.cfName},${fmt(m.probability, 6)},${fmt(m.reference, 6)},${fmt(m.alpha, 6)}`)];
    name = 'order_sro';
  }
  download(`expmcs_${name}_${ts()}.csv`, rows.join('\n'), 'text/csv');
}

function exportXyz() {
  if (state && state.xyz) download(`expmcs_supercell_${ts()}.xyz`, state.xyz, 'text/plain');
  else toast('No atom snapshot in this result.');
}

function exportPng() {
  const activePanel = document.querySelector('.panel:not(.hidden)');
  const cvs = activePanel ? [...activePanel.querySelectorAll('canvas')].filter(c => c.offsetParent) : [];
  if (!cvs.length || !state) return toast('Nothing to export yet.');
  cvs.forEach(cv => {
    const a = document.createElement('a');
    a.href = cv.toDataURL('image/png');
    a.download = `expmcs_${activeTab()}_${cv.id.replace('Canvas', '')}_${ts()}.png`; a.click();
  });
  toast(`Saved ${cvs.length} image${cvs.length > 1 ? 's' : ''}`);
}

function animate() {
  if (state && $('autoSpin').checked && !dragging && $('supercellCanvas').offsetParent) {
    rotY += 0.008; drawSupercell();
  }
  requestAnimationFrame(animate);
}

// Heartbeat so the launcher can exit when the UI is closed (fallback path).
setInterval(() => fetch('/api/ping').catch(() => {}), 5000);
fetch('/api/ping').catch(() => {});

init();
