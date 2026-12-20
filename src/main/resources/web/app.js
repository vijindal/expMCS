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
  $('systemSelect').onchange = updateTempBadge;
  $('themeBtn').onclick = () => {
    const dark = document.body.classList.toggle('dark');
    $('themeBtn').textContent = dark ? 'Light' : 'Dark';
    renderAll();
  };
  $('drawerBtn').onclick = () => $('drawer').classList.toggle('hidden');
  $('closeDrawerBtn').onclick = () => $('drawer').classList.add('hidden');

  $('srcCvcf').onclick = () => {
    srcMode = 'cvcf';
    $('srcCvcf').classList.add('active'); $('srcVij').classList.remove('active');
    $('cvcfFields').classList.remove('hidden'); $('vijFields').classList.add('hidden');
  };
  $('srcVij').onclick = () => {
    srcMode = 'vij';
    $('srcVij').classList.add('active'); $('srcCvcf').classList.remove('active');
    $('vijFields').classList.remove('hidden'); $('cvcfFields').classList.add('hidden');
    $('lInput').value = Math.max(5, Number($('lInput').value) || 6);
    $('tInput').value = 800;
    $('eqInput').value = 600;
    $('avInput').value = 400;
  };
  $('modeSelect').onchange = () => {
    $('kappaWrap').classList.toggle('hidden', $('modeSelect').value !== 'vcsgc');
  };
  $('vijFileInput').onchange = async e => {
    const f = e.target.files[0];
    if (f) { uploadedVij = await f.text(); $('runStatus').textContent = `Loaded ${f.name}`; }
  };

  $('runBtn').onclick = runSimulation;
  $('runMapBtn').onclick = runCompositionMap;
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
    setBanner('errorBanner', 'File error: ' + e.message);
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
    activeJob = { id, es };
    let settled = false;
    const end = fn => { if (settled) return; settled = true; es.close(); activeJob = null; fn(); };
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
  if (activeJob) fetch('/api/job/cancel?id=' + activeJob.id, { method: 'POST' });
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

async function runSimulation() {
  if (activeJob) { cancelJob(); $('runStatus').textContent = 'Stopping…'; return; }
  setBanner('errorBanner', null);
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

async function runCompositionMap() {
  if (activeJob) { cancelJob(); $('mapStatus').textContent = 'Stopping…'; return; }
  setBanner('errorBanner', null);
  setRunning($('runMapBtn'), true, 'Compute Map');
  $('mapProgWrap').classList.remove('hidden');
  setBar('mapBar', -1);
  $('mapStatus').textContent = 'Starting…';
  const mapProgress = (msg, frac) => { $('mapStatus').textContent = msg; setBar('mapBar', frac); };
  try {
    const sysId = $('systemSelect').value;
    const sys = systems.find(s => s.id === sysId);
    const k = sys ? sys.numComp : 3;
    const prop = $('mapProp').value;
    const T = Number($('mapT').value);
    if (k === 3) {
      const data = await runJob('ternary',
        { systemId: sysId, T, property: prop, n: 6, L: 4, nEquil: 20, nAvg: 40 }, mapProgress);
      $('mapTitle1').textContent = `${data.elements.join('-')} · ${data.quantity} (${T} K)`;
      $('mapTitle2').textContent = '';
      drawTernaryMap($('mapCanvas1'), data);
      const ctx2 = $('mapCanvas2').getContext('2d'); ctx2.clearRect(0, 0, $('mapCanvas2').width, $('mapCanvas2').height);
    } else if (k === 4) {
      const data = await runJob('square',
        { systemId: sysId, T, property: prop, n: 5, L: 4, nEquil: 20, nAvg: 40 }, mapProgress);
      $('mapTitle1').textContent = `${data.standard.slotOrder.join('-')} (${T} K)`;
      $('mapTitle2').textContent = `${data.swapped.slotOrder.join('-')} (swapped)`;
      drawSquareMap($('mapCanvas1'), data.standard);
      drawSquareMap($('mapCanvas2'), data.swapped);
    } else {
      throw new Error('Select a ternary (3c) or quaternary (4c) system for composition maps.');
    }
  } catch (e) {
    if (e.message !== 'Cancelled') setBanner('errorBanner', e.message);
  } finally {
    setRunning($('runMapBtn'), false, 'Compute Map');
    $('mapProgWrap').classList.add('hidden');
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
    $('kpiSSub').textContent = Number.isFinite(k.gibbsEnergy) ? `G = ${Math.round(k.gibbsEnergy).toLocaleString()} J/mol` : 'J/(mol·K)';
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
  $('clusterMeta').textContent = `atoms=${cl.totalSoluteAtoms} · clusters=${cl.clusterCount} · largest=${cl.largestClusterSize} · ⟨s⟩_w=${fmt(cl.weightAvgClusterSize, 2)} · percolates=${cl.percolates}`;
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

function drawDiffraction() {
  const c = $('sqCanvas');
  if (!state || !state.diffraction || !c.offsetParent) return;
  const d = state.diffraction;
  const grid = sqMode === 'neutron' ? d.h0lNeutron : d.h0lXray;
  const { ctx, w, h } = fit(c);
  ctx.clearRect(0, 0, w, h);
  const N = d.gridN, padL = 36, padB = 24, pw = w - padL - 12, ph = h - padB - 12;
  const cw = pw / N, ch = ph / N;
  let vmax = 1e-9;
  for (let i = 0; i < N; i++) for (let j = 0; j < N; j++) vmax = Math.max(vmax, grid[i][j]);
  for (let i = 0; i < N; i++) {
    for (let j = 0; j < N; j++) {
      const t = Math.pow(grid[i][j] / vmax, 0.55);
      const r = Math.round(15 + 230 * t), g = Math.round(45 + 170 * t), b = Math.round(95 + 40 * (1 - t) - 65 * t * t);
      ctx.fillStyle = `rgb(${r},${g},${b})`;
      ctx.fillRect(padL + i*cw, 8 + (N - 1 - j)*ch, cw + 0.6, ch + 0.6);
    }
  }
  ctx.fillStyle = css('--muted', '#6b7280'); ctx.font = '11px monospace'; ctx.textAlign = 'center';
  ctx.fillText(`h (${d.hRange[0]} .. ${d.hRange[1]})`, padL + pw/2, h - 6);
  $('sqCaption').textContent = `${sqMode === 'neutron' ? 'Neutron' : 'X-ray'} I(0,0,1) = ${fmt(sqMode === 'neutron' ? d.iNeutH : d.iXrayH, 2)} (off-peak neutron I(0,0,0.5) = ${fmt(d.iNeutOff, 2)})`;

  // Powder Debye
  const pc = $('powderCanvas');
  const pf = fit(pc);
  pf.ctx.clearRect(0, 0, pf.w, pf.h);
  const pArr = sqMode === 'neutron' ? d.powderNeutron : d.powderXray;
  const laue = sqMode === 'neutron' ? d.laueNeutron : d.laueXray;
  const ymax = Math.max(laue * 1.6, ...pArr) * 1.05;
  const pL = 38, pB = 24, ppw = pf.w - pL - 12, pph = pf.h - pB - 12;
  pf.ctx.strokeStyle = css('--border', '#e5e7eb');
  pf.ctx.beginPath(); pf.ctx.moveTo(pL, 8); pf.ctx.lineTo(pL, pf.h - pB); pf.ctx.lineTo(pf.w - 12, pf.h - pB); pf.ctx.stroke();
  pf.ctx.setLineDash([4, 4]); pf.ctx.strokeStyle = css('--muted', '#6b7280');
  const ly0 = pf.h - pB - (laue / ymax) * pph;
  pf.ctx.beginPath(); pf.ctx.moveTo(pL, ly0); pf.ctx.lineTo(pL + ppw, ly0); pf.ctx.stroke(); pf.ctx.setLineDash([]);
  pf.ctx.strokeStyle = css('--primary', '#0f766e'); pf.ctx.lineWidth = 2; pf.ctx.beginPath();
  pArr.forEach((v, i) => {
    const x = pL + (i / (pArr.length - 1)) * ppw;
    const y = pf.h - pB - (v / ymax) * pph;
    if (i === 0) pf.ctx.moveTo(x, y); else pf.ctx.lineTo(x, y);
  });
  pf.ctx.stroke();
  pf.ctx.fillStyle = css('--muted', '#6b7280'); pf.ctx.font = '11px monospace'; pf.ctx.textAlign = 'center';
  pf.ctx.fillText('q (Å⁻¹)', pL + ppw/2, pf.h - 6);

  // S_αβ(0,0,1) readout
  const els = state.elements || [];
  let rows = '';
  for (let i = 0; i < els.length; i++) {
    for (let j = i + 1; j < els.length; j++) {
      rows += `<div class="kv-row"><span class="muted">S_${els[i]}${els[j]}(0,0,1)</span><span>${fmt(d.sH[i][j], 3)}</span></div>`;
    }
  }
  $('shReadout').innerHTML = rows;
}

function drawLinePlot(canvas, xs, seriesList) {
  if (!canvas.offsetParent || xs.length < 2) return;
  const { ctx, w, h } = fit(canvas);
  ctx.clearRect(0, 0, w, h);
  const allY = seriesList.flatMap(s => s.y).filter(Number.isFinite);
  if (!allY.length) return;
  const xmin = Math.min(...xs), xmax = Math.max(...xs);
  const ymin = Math.min(...allY), ymax = Math.max(...allY);
  const dy = (ymax - ymin) || 1;
  const pL = 58, pB = 26, pw = w - pL - 16, ph = h - pB - 14;
  ctx.strokeStyle = css('--border', '#e5e7eb');
  ctx.beginPath(); ctx.moveTo(pL, 10); ctx.lineTo(pL, h - pB); ctx.lineTo(w - 16, h - pB); ctx.stroke();
  seriesList.forEach(s => {
    ctx.strokeStyle = s.color; ctx.lineWidth = 2; ctx.beginPath();
    let started = false;
    s.y.forEach((yv, i) => {
      if (!Number.isFinite(yv)) return;
      const x = pL + ((xs[i] - xmin) / ((xmax - xmin) || 1)) * pw;
      const y = h - pB - ((yv - ymin) / dy) * ph;
      if (!started) { ctx.moveTo(x, y); started = true; } else ctx.lineTo(x, y);
    });
    ctx.stroke();
  });
  ctx.fillStyle = css('--muted', '#6b7280'); ctx.font = '10.5px monospace';
  ctx.textAlign = 'right'; ctx.fillText(ymax.toFixed(1), pL - 6, 14); ctx.fillText(ymin.toFixed(1), pL - 6, h - pB);
  ctx.textAlign = 'center'; ctx.fillText('T (K)', pL + pw/2, h - 7);
}

function drawTernaryMap(canvas, data) {
  const { ctx, w, h } = fit(canvas);
  ctx.clearRect(0, 0, w, h);
  const cx = w/2, r = Math.min(w * 0.72, h * 0.85);
  const top = [cx, (h - r * 0.866)/2], left = [cx - r/2, top[1] + r * 0.866], right = [cx + r/2, top[1] + r * 0.866];
  const vals = data.points.map(p => p.value).filter(Number.isFinite);
  const vmin = Math.min(...vals), vmax = Math.max(...vals), dv = (vmax - vmin) || 1;
  ctx.beginPath(); ctx.moveTo(...top); ctx.lineTo(...left); ctx.lineTo(...right); ctx.closePath();
  ctx.strokeStyle = css('--border', '#9ca3af'); ctx.stroke();
  for (const p of data.points) {
    if (!Number.isFinite(p.value)) continue;
    const x = p.fa * left[0] + p.fb * right[0] + p.fc * top[0];
    const y = p.fa * left[1] + p.fb * right[1] + p.fc * top[1];
    const t = (p.value - vmin) / dv;
    ctx.fillStyle = `rgb(${Math.round(15 + 225*t)},${Math.round(118 + 60*(1-Math.abs(t-0.5)*2))},${Math.round(110 + 90*(1-t))})`;
    ctx.beginPath(); ctx.arc(x, y, 7, 0, Math.PI * 2); ctx.fill();
  }
  ctx.fillStyle = css('--fg', '#1f2937'); ctx.font = 'bold 12px sans-serif'; ctx.textAlign = 'center';
  ctx.fillText(data.elements[2], top[0], top[1] - 10);
  ctx.fillText(data.elements[0], left[0] - 16, left[1] + 4);
  ctx.fillText(data.elements[1], right[0] + 16, right[1] + 4);
}

function drawSquareMap(canvas, data) {
  const { ctx, w, h } = fit(canvas);
  ctx.clearRect(0, 0, w, h);
  const sz = Math.min(w, h) - 60, x0 = (w - sz)/2, y0 = (h - sz)/2;
  const vals = data.points.map(p => p.value).filter(Number.isFinite);
  const vmin = Math.min(...vals), vmax = Math.max(...vals), dv = (vmax - vmin) || 1;
  const step = sz / Math.max(1, Math.sqrt(data.points.length) - 1);
  for (const p of data.points) {
    if (!Number.isFinite(p.value)) continue;
    const t = (p.value - vmin) / dv;
    ctx.fillStyle = `rgb(${Math.round(15 + 225*t)},${Math.round(118 + 60*(1-Math.abs(t-0.5)*2))},${Math.round(110 + 90*(1-t))})`;
    ctx.fillRect(x0 + p.X * sz - step/2, y0 + (1 - p.Y) * sz - step/2, step + 1, step + 1);
  }
  ctx.strokeStyle = css('--fg', '#1f2937'); ctx.strokeRect(x0, y0, sz, sz);
  const so = data.slotOrder;
  ctx.fillStyle = css('--fg', '#1f2937'); ctx.font = 'bold 11.5px sans-serif'; ctx.textAlign = 'center';
  ctx.fillText(so[0], x0 - 14, y0 + 6); ctx.fillText(so[1], x0 - 14, y0 + sz + 4);
  ctx.fillText(so[2], x0 + sz + 14, y0 + sz + 4); ctx.fillText(so[3], x0 + sz + 14, y0 + 6);
}

function renderAll() {
  if (!state) return;
  drawSupercell(); drawSro(); drawClusters(); drawDiffraction();
  const ser = state.series || [];
  if (ser.length >= 2) {
    const Ts = ser.map(s => s.T);
    drawLinePlot($('hgCanvas'), Ts, [{ y: ser.map(s => s.H), color: '#0f766e' }, { y: ser.map(s => s.G), color: '#2563eb' }]);
    drawLinePlot($('scvCanvas'), Ts, [{ y: ser.map(s => s.S), color: '#059669' }, { y: ser.map(s => s.Cv), color: '#d97706' }]);
  }
}

function download(name, content, type) {
  const a = document.createElement('a');
  a.href = URL.createObjectURL(new Blob([content], { type }));
  a.download = name; a.click();
}

function exportCsv() {
  if (!state) return;
  const rows = (state.series && state.series.length)
    ? ['T,H,S,G,Cv,acceptRate', ...state.series.map(p => `${p.T},${p.H},${p.S},${p.G},${p.Cv},${p.acceptRate}`)]
    : ['cfName,probability,reference,alpha', ...(state.multipointSro || []).map(m => `${m.cfName},${m.probability},${m.reference},${m.alpha}`)];
  download('expmcs_export.csv', rows.join('\n'), 'text/csv');
}

function exportXyz() {
  if (state && state.xyz) download('expmcs_supercell.xyz', state.xyz, 'text/plain');
}

function exportPng() {
  const activePanel = document.querySelector('.panel:not(.hidden)');
  const cv = activePanel && activePanel.querySelector('canvas');
  if (!cv) return;
  const a = document.createElement('a');
  a.href = cv.toDataURL('image/png');
  a.download = 'expmcs_plot.png'; a.click();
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
