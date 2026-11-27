/* MarketPulse - dashboard admin. Aucune dépendance hormis Chart.js (embarqué dans /assets/vendor). */
(function () {
  'use strict';

  const MAX_POINTS = 300;           // 5 min à 1 point/s
  const css = getComputedStyle(document.documentElement);
  const color = name => css.getPropertyValue(name).trim();
  const charts = {};                // symbole -> Chart
  const lastPx = {};                // symbole -> dernier prix
  const firstPx = {};               // symbole -> premier prix vu (variation affichée)
  let symbols = [];

  // ------------------------------------------------------------------ utilitaires
  const $ = id => document.getElementById(id);
  const num = v => (typeof v === 'number' && isFinite(v)) ? v : NaN;
  const fmt = (v, d = 2) => isFinite(num(v)) ? num(v).toFixed(d) : '–';
  const pct = v => isFinite(num(v)) ? (v >= 0 ? '+' : '') + num(v).toFixed(2) + ' %' : '–';
  const hhmmss = ts => new Date(ts).toLocaleTimeString('fr-FR', { hour12: false });

  function toast(msg) {
    const t = $('toast');
    t.textContent = msg;
    t.classList.add('show');
    clearTimeout(toast.timer);
    toast.timer = setTimeout(() => t.classList.remove('show'), 3500);
  }

  async function api(path, opts = {}) {
    const res = await fetch(path, Object.assign({ headers: { 'Content-Type': 'application/json' } }, opts));
    if (res.status === 401) { location.href = '/login'; throw new Error('non authentifié'); }
    const body = res.headers.get('content-type')?.includes('json') ? await res.json() : null;
    if (!res.ok) throw new Error((body && body.error) || ('HTTP ' + res.status));
    return body;
  }

  function fillSelect(el, values, selected) {
    el.innerHTML = values.map(v => `<option${v === selected ? ' selected' : ''}>${v}</option>`).join('');
  }

  // ------------------------------------------------------------------ courbes
  function makeChart(sym) {
    const card = document.createElement('div');
    card.className = 'card';
    card.innerHTML = `<div class="chart-head"><span class="sym">${sym}</span>
      <span><span class="px" id="px-${sym}">–</span> <span class="small" id="chg-${sym}"></span></span></div>
      <div class="chart-box"><canvas id="c-${sym}" aria-label="Prix de ${sym}"></canvas></div>`;
    $('charts').appendChild(card);
    charts[sym] = new Chart($('c-' + sym), {
      type: 'line',
      data: { datasets: [{ label: sym, data: [], borderColor: color('--series-1'), borderWidth: 2,
        pointRadius: 0, pointHoverRadius: 4, tension: 0, fill: false }] },
      options: {
        animation: false, parsing: false, normalized: true, maintainAspectRatio: false,
        interaction: { mode: 'nearest', axis: 'x', intersect: false },
        plugins: { legend: { display: false },
          tooltip: { callbacks: { title: it => hhmmss(it[0].parsed.x), label: it => sym + ' ' + fmt(it.parsed.y) } } },
        scales: {
          x: { type: 'linear', ticks: { maxTicksLimit: 4, color: color('--text-muted'), callback: v => hhmmss(v) },
               grid: { color: color('--grid') } },
          y: { ticks: { maxTicksLimit: 4, color: color('--text-muted') }, grid: { color: color('--grid') } }
        }
      }
    });
  }

  function addPoint(sym, ts, price) {
    const ch = charts[sym];
    if (!ch) return;
    const data = ch.data.datasets[0].data;
    const last = data[data.length - 1];
    if (last && ts - last.x < 1000) { last.y = price; } else { data.push({ x: ts, y: price }); }
    while (data.length > MAX_POINTS) data.shift();
    if (firstPx[sym] === undefined) firstPx[sym] = price;
    lastPx[sym] = price;
  }

  function refreshHeads() {
    for (const s of symbols) {
      if (lastPx[s] === undefined) continue;
      $('px-' + s).textContent = fmt(lastPx[s]);
      const c = (lastPx[s] / firstPx[s] - 1) * 100;
      const el = $('chg-' + s);
      el.textContent = pct(c);
      el.className = 'small ' + (c >= 0 ? 'chg-up' : 'chg-down');
    }
  }

  function redraw() {
    for (const s of symbols) charts[s].update('none');
    refreshHeads();
  }

  // ------------------------------------------------------------------ état
  function setBadge(id, ok, text) {
    const el = $(id);
    el.className = 'badge ' + (ok === null ? 'badge-unknown' : ok ? 'badge-ok' : 'badge-ko');
    (id === 'collector' ? $('collector-text') : el).textContent = text;
  }

  function showStatus(st) {
    const c = st.collector;
    if (c.msSinceLastHeartbeat < 0) setBadge('collector', false, 'Collecteur : aucun heartbeat');
    else setBadge('collector', c.online, c.online
      ? `Collecteur EN LIGNE (${(c.msSinceLastHeartbeat / 1000).toFixed(1)} s)`
      : `Collecteur HORS LIGNE depuis ${(c.msSinceLastHeartbeat / 1000).toFixed(0)} s`);
    setBadge('finnhub', c.online ? c.finnhubConnected : null,
      'Finnhub : ' + (!c.online ? '?' : c.finnhubConnected ? 'connecté' : 'déconnecté'));
    if (st.compute) setBadge('compute', st.compute.available, 'Calcul : ' + (st.compute.available ? 'OK' : 'indisponible'));
    if (st.network) {
      $('tick-group').textContent = st.network.ticks;
      $('collector').title = 'État du collecteur (heartbeats ' + st.network.heartbeats + ', hors ligne après ' + (c.timeoutMs / 1000) + ' s)';
    }
    $('lost').textContent = st.flow.lost;
    $('received').textContent = st.flow.received;
  }

  // ------------------------------------------------------------------ WebSocket
  function connectWs() {
    const ws = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws');
    ws.onmessage = ev => {
      const m = JSON.parse(ev.data);
      if (m.type === 'ticks') m.data.forEach(t => addPoint(t.s, Date.now(), t.p));
      else if (m.type === 'status') showStatus(m.data);
      else if (m.type === 'collector') toast(m.data.online ? 'Collecteur de nouveau EN LIGNE' : 'Collecteur HORS LIGNE (6 s sans heartbeat)');
      else if (m.type === 'alert') onAlert(m.data);
    };
    ws.onclose = () => { setBadge('collector', null, 'Dashboard déconnecté…'); setTimeout(connectWs, 2000); };
  }

  // ------------------------------------------------------------------ analytique (RMI via /api)
  let sectorChart;
  async function loadAnalytics() {
    try {
      const [c1, c2] = await Promise.all([
        api('/api/analytics/correlation?a=NVDA&b=AMD&window=120'),
        api('/api/analytics/correlation?a=NVDA&b=INTC&window=120')]);
      $('corr-nvda-amd').textContent = fmt(c1.value);
      $('corr-nvda-intc').textContent = fmt(c2.value);
      const sectors = await api('/api/analytics/sectors');
      showSectors(sectors);
      const movers = await api('/api/analytics/movers?n=3');
      $('movers').tBodies[0].innerHTML = movers.map(m =>
        `<tr><td>${m.symbol}</td><td>${fmt(m.firstPrice)}</td><td>${fmt(m.lastPrice)}</td>
         <td class="${m.changePct >= 0 ? 'chg-up' : 'chg-down'}">${pct(m.changePct)}</td></tr>`).join('');
    } catch (e) { /* vm-compute indisponible : le badge l'indique déjà */ }
  }

  function showSectors(s) {
    const labels = Object.keys(s);
    const values = labels.map(k => num(s[k]));
    $('sector-table').tBodies[0].innerHTML = labels.map((k, i) =>
      `<tr><td>${k}</td><td class="${values[i] >= 0 ? 'chg-up' : 'chg-down'}">${pct(values[i])}</td></tr>`).join('');
    if (!sectorChart) {
      sectorChart = new Chart($('sector-chart'), {
        type: 'bar',
        data: { labels, datasets: [{ data: values, backgroundColor: color('--series-1'), borderRadius: 4, barThickness: 22 }] },
        options: { indexAxis: 'y', animation: false, maintainAspectRatio: false,
          plugins: { legend: { display: false }, tooltip: { callbacks: { label: it => pct(it.parsed.x) } } },
          scales: { x: { ticks: { color: color('--text-muted'), callback: v => v + ' %' }, grid: { color: color('--grid') } },
                    y: { ticks: { color: color('--text-secondary') }, grid: { display: false } } } }
      });
    } else {
      sectorChart.data.labels = labels;
      sectorChart.data.datasets[0].data = values;
      sectorChart.update('none');
    }
  }

  // ------------------------------------------------------------------ alertes et ordres
  function onAlert(a) {
    const li = document.createElement('li');
    li.textContent = `${hhmmss(a.triggeredAt)} : ${a.symbol} ${a.condition === 'ABOVE' ? '≥' : '≤'} ${fmt(a.threshold)} (prix ${fmt(a.price)})`;
    $('alert-feed').prepend(li);
    toast('Alerte déclenchée : ' + li.textContent);
    loadAlerts();
  }

  async function loadAlerts() {
    try {
      const list = await api('/api/alerts');
      $('alerts').tBodies[0].innerHTML = list.map(a =>
        `<tr><td>${a.id}</td><td>${a.symbol}</td><td>${a.condition === 'ABOVE' ? '≥' : '≤'} ${fmt(a.threshold)}</td>
         <td>${a.state}${a.state === 'TRIGGERED' ? ' à ' + fmt(a.triggerPrice) : ''}</td>
         <td>${a.active ? `<button class="link" data-cancel="${a.id}" title="Annuler">annuler</button>` : ''}</td></tr>`).join('');
    } catch (e) { /* ignoré */ }
  }

  async function loadOrders() {
    try {
      const list = await api('/api/orders');
      $('orders').tBodies[0].innerHTML = list.map(o =>
        `<tr><td>${o.id}</td><td>${o.symbol}</td><td>${o.side === 'BUY' ? 'Achat' : 'Vente'}</td><td>${o.quantity}</td>
         <td title="${o.message || ''}">${o.status}</td><td>${fmt(o.executedPrice)}</td></tr>`).join('');
    } catch (e) { /* ignoré */ }
  }

  function bindForms() {
    $('corr-form').onsubmit = async ev => {
      ev.preventDefault();
      try {
        const r = await api(`/api/analytics/correlation?a=${$('corr-a').value}&b=${$('corr-b').value}&window=120`);
        $('corr-custom').textContent = fmt(r.value);
      } catch (e) { toast(e.message); }
    };
    $('ind-form').onsubmit = async ev => {
      ev.preventDefault();
      try {
        const r = await api(`/api/analytics/indicators?symbol=${$('ind-symbol').value}&window=${$('ind-window').value}`);
        $('ind-ma').textContent = fmt(r.movingAverage);
        $('ind-vol').textContent = fmt(r.volatility, 4);
      } catch (e) { toast(e.message); }
    };
    // seuil proposé : dernier prix + 0,1 % (démo : alerte « juste au-dessus du prix »)
    const suggestThreshold = () => {
      const p = lastPx[$('alert-symbol').value];
      if (p !== undefined) $('alert-threshold').value = (p * 1.001).toFixed(2);
    };
    $('alert-symbol').onchange = suggestThreshold;
    $('alert-threshold').onfocus = () => { if (!$('alert-threshold').value) suggestThreshold(); };
    $('alert-form').onsubmit = async ev => {
      ev.preventDefault();
      try {
        const r = await api('/api/alerts', { method: 'POST', body: JSON.stringify({
          symbol: $('alert-symbol').value, condition: $('alert-cond').value, threshold: parseFloat($('alert-threshold').value) }) });
        toast('Alerte #' + r.id + ' créée');
        loadAlerts();
      } catch (e) { toast('Erreur : ' + e.message); }
    };
    $('alerts').onclick = async ev => {
      const id = ev.target.dataset && ev.target.dataset.cancel;
      if (!id) return;
      try { await api('/api/alerts/' + id, { method: 'DELETE' }); loadAlerts(); } catch (e) { toast(e.message); }
    };
    $('order-form').onsubmit = async ev => {
      ev.preventDefault();
      try {
        const r = await api('/api/orders', { method: 'POST', body: JSON.stringify({
          symbol: $('order-symbol').value, side: $('order-side').value, quantity: parseInt($('order-qty').value, 10) }) });
        toast('Ordre simulé #' + r.id + ' envoyé dans la queue');
        loadOrders();
        setTimeout(loadOrders, 800);
      } catch (e) { toast('Erreur : ' + e.message); }
    };
  }

  // ------------------------------------------------------------------ démarrage
  async function init() {
    symbols = await api('/api/symbols');
    symbols.forEach(makeChart);
    ['corr-a', 'ind-symbol', 'alert-symbol', 'order-symbol'].forEach(id => fillSelect($(id), symbols, 'NVDA'));
    fillSelect($('corr-b'), symbols, 'AMD');
    const hist = await api('/api/history');
    for (const s of symbols) (hist[s] || []).forEach(p => addPoint(s, p[0], p[1]));
    redraw();
    bindForms();
    api('/api/status').then(showStatus).catch(() => {});
    connectWs();
    setInterval(redraw, 1000);
    loadAnalytics(); setInterval(loadAnalytics, 10000);
    loadAlerts(); setInterval(loadAlerts, 5000);
    loadOrders(); setInterval(loadOrders, 3000);
  }
  init().catch(e => toast('Erreur de chargement : ' + e.message));
})();
