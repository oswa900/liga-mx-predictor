'use strict';

// Los textos se insertan siempre con textContent, nunca como HTML. Los estilos dinámicos se asignan
// con la propiedad style, compatible con la política de seguridad (CSP) del servidor.
const $ = (sel) => document.querySelector(sel);
const SVG = 'http://www.w3.org/2000/svg';
const ZONE = 'America/Mexico_City';
const MODELS = {
  FREQUENCY: 'Frecuencia histórica', ELO: 'Elo', DIXON_COLES: 'Dixon-Coles', NAIVE_BAYES: 'Naive Bayes',
  LOGISTIC: 'Regresión logística', KNN: 'KNN', RANDOM_FOREST: 'Random Forest', XGBOOST: 'XGBoost',
  ENSEMBLE: 'Ensamble',
};
const STAGES = {
  REGULAR: 'Temporada regular', PLAYIN: 'Play-in', QUARTERFINAL: 'Cuartos de final', SEMIFINAL: 'Semifinal',
  FINAL: 'Final', UNKNOWN: 'Fase sin confirmar',
};
const FAMILIES = {
  RESULT: 'Resultado (1X2)', DOUBLE_CHANCE: 'Doble oportunidad', GOALS: 'Más/menos goles', BTTS: 'Ambos anotan',
};
const RULES = { ACTIVE: 'Activa', EXPERIMENTAL: 'Experimental', DISABLED: 'Desactivada' };

function el(tag, attrs = {}, ...children) {
  const n = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v === null || v === undefined || v === false) continue;
    if (k === 'class') n.className = v;
    else n.setAttribute(k, v === true ? '' : v);
  }
  n.append(...children.flat().filter((c) => c !== null && c !== undefined && c !== false));
  return n;
}
function svg(tag, attrs = {}, text) {
  const n = document.createElementNS(SVG, tag);
  for (const [k, v] of Object.entries(attrs)) n.setAttribute(k, v);
  if (text !== undefined) n.textContent = text;
  return n;
}
const pct = (v, d = 0) => (Number.isFinite(v) ? `${(100 * v).toFixed(d)}%` : '–');
const num = (v, d = 2) => (Number.isFinite(v) ? v.toFixed(d) : '–');
const signed = (v, d = 1) => (Number.isFinite(v) ? `${v >= 0 ? '+' : ''}${(100 * v).toFixed(d)}%` : '–');
const day = (iso) => new Intl.DateTimeFormat('es-MX', { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' })
  .format(new Date(`${iso}T12:00:00Z`));
const time = (iso) => new Intl.DateTimeFormat('es-MX', { hour: '2-digit', minute: '2-digit', hourCycle: 'h23', timeZone: ZONE })
  .format(new Date(iso));
const stamp = (iso) => (iso ? new Intl.DateTimeFormat('es-MX', { dateStyle: 'medium', timeStyle: 'short', timeZone: ZONE })
  .format(new Date(iso)) : 'nunca');

async function api(path, body) {
  const opts = body === undefined ? {} : {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  };
  const r = await fetch(path, opts);
  const data = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(data.error || data.title || `Error ${r.status}`);
  return data;
}

function notice(title, text, kind = '') {
  return el('div', { class: `notice ${kind}` }, title && el('strong', {}, title), text);
}
function table(headers, rows, caption) {
  // Los encabezados que empiezan con # son columnas numéricas.
  const numeric = headers.map((h) => h.startsWith('#'));
  return el('div', { class: 'scroll' }, el('table', {},
    caption && el('caption', { class: 'muted' }, caption),
    el('thead', {}, el('tr', {}, headers.map((h, i) => el('th', { class: numeric[i] && 'n', scope: 'col' }, h.replace('#', ''))))),
    el('tbody', {}, rows.map((r) => el('tr', { class: r.chosen && 'chosen' },
      (r.cells || r).map((c, i) => el('td', { class: numeric[i] && 'n' }, c)))))));
}

// ---------- Información al pasar el cursor o usar el teclado ----------

function tip(node, value, label) {
  node.setAttribute('data-tip', '');
  node.setAttribute('tabindex', '0');
  node.setAttribute('aria-label', `${label}: ${value}`);
  const box = $('#tip');
  const show = (x, y) => {
    box.replaceChildren(el('b', {}, value), label);
    box.hidden = false;
    const r = box.getBoundingClientRect();
    box.style.left = `${Math.max(8, Math.min(x + 12, innerWidth - r.width - 8))}px`;
    box.style.top = `${Math.max(8, y - r.height - 10)}px`;
  };
  node.addEventListener('pointermove', (e) => show(e.clientX, e.clientY));
  node.addEventListener('focus', () => {
    const r = node.getBoundingClientRect();
    show(r.left + r.width / 2, r.top);
  });
  for (const ev of ['pointerleave', 'blur']) node.addEventListener(ev, () => { box.hidden = true; });
  return node;
}

// ---------- Predicción ----------

function outcomeBar(p, home, away) {
  const items = [['home', `Gana ${home}`, p[0]], ['draw', 'Empate', p[1]], ['away', `Gana ${away}`, p[2]]];
  const bar = el('div', { class: 'bar', role: 'group', 'aria-label': 'Probabilidades del resultado' });
  for (const [cls, label, v] of items) {
    const s = el('span', { class: cls, role: 'img' });
    s.style.flexGrow = String(v);
    s.style.flexBasis = '0';
    bar.append(tip(s, pct(v, 1), label));
  }
  return [bar, el('ul', { class: 'legend' }, items.map(([cls, label, v]) => el('li', {},
    el('i', { class: cls }), `${label} `, el('strong', {}, pct(v)))))];
}

function heatmap(r, home, away) {
  const max = Math.max(...r.grid.flat());
  const head = el('tr', {}, el('th', {}), [0, 1, 2, 3, 4, 5].map((g) => el('th', { scope: 'col' }, String(g))));
  const rows = r.grid.map((line, h) => el('tr', {}, el('th', { scope: 'row' }, String(h)), line.map((v, a) => {
    const td = el('td', {}, pct(v, v < 0.1 ? 1 : 0));
    td.style.backgroundColor = `rgb(var(--heat) / ${(0.06 + 0.54 * (v / max)).toFixed(2)})`;
    return tip(td, pct(v, 1), `${home} ${h} - ${a} ${away}`);
  })));
  return el('div', { class: 'scroll' },
    el('p', { class: 'muted' }, `Filas: goles de ${home}. Columnas: goles de ${away}. Más intenso = más probable.`),
    el('table', { class: 'heat' }, el('thead', {}, head), el('tbody', {}, rows)));
}

function suggestionText(s) {
  return [
    `${s.label}: ${pct(s.probability)} de probabilidad (lo normal es ${pct(s.baseRate)}). `,
    `Cuota mínima justa: ${num(s.fairOdds)}, sin margen de seguridad. `,
    `En la prueba, este tipo acertó ${pct(s.historyRate, 1)} en ${s.historyCases} casos; lo normal era ${pct(s.historyBase, 1)}. `,
    s.advantageProven ? 'Superó lo normal en la prueba, pero eso no garantiza ganancias: depende de la cuota.'
      : '⚠ Ventaja no demostrada.',
  ].join('');
}

function details(r, home, away) {
  return el('details', {}, el('summary', {}, 'Ver marcadores, mercados y modelos'),
    el('h3', {}, 'Marcadores más probables'),
    el('p', {}, r.scores.map((s) => `${s.home}-${s.away} (${pct(s.probability)})`).join(' · ')),
    heatmap(r, home, away),
    el('h3', {}, 'Mercados'),
    table(['Opción', 'Tipo', '#Probabilidad', '#Normal', '#Cuota mínima justa'],
      r.markets.map((m) => [m.label, m.family, pct(m.probability), pct(m.baseRate), num(m.fairOdds)])),
    el('h3', {}, 'Comparación de modelos'),
    table(['Modelo', '#Local', '#Empate', '#Visitante'], Object.entries(r.models)
      .map(([k, p]) => [MODELS[k] || k, ...p.map((v) => pct(v))])),
    el('details', {}, el('summary', {}, 'Variables del partido'),
      el('p', { class: 'muted' }, 'Son los datos disponibles antes del partido; el modelo elegido usa solo una parte. No indican causas.'),
      table(['Variable', '#Valor'], Object.entries(r.features).map(([k, v]) => [k, v === null ? 'sin dato' : num(v, 3)]))),
    el('p', { class: 'muted' }, `Modelo ${r.modelVersion}. Datos hasta ${r.dataEnd}.`));
}

function prediction(r, home, away) {
  return [
    ...outcomeBar(r.shown, home, away),
    el('p', { class: 'muted' }, `Goles esperados: ${num(r.expectedHome, 1)} - ${num(r.expectedAway, 1)}. `,
      r.usesOdds ? 'El resultado combina el modelo con cuotas recientes (no son las de cierre con las que se entrenó).'
        : 'Solo usa el modelo, sin cuotas.'),
    r.warnings.map((w) => el('p', { class: 'muted' }, `⚠ ${w}.`)),
  ];
}

function matchCard(v) {
  const m = v.match;
  const leg = m.leg === 1 ? ' (ida)' : m.leg === 2 ? ' (vuelta)' : '';
  const status = { CONFIRMED: '✓ Horario confirmado', CONFLICT: '⚠ Horario sin confirmar', UNCONFIRMED: '⚠ Horario sin confirmar' }[m.status];
  const card = el('article', { class: 'card' },
    el('div', { class: 'head' }, el('span', { class: 'teams' }, `${v.homeName} vs ${v.awayName}`),
      el('span', {}, `${day(m.date)}, ${m.kickoff ? time(m.kickoff) : 'hora por definir'}`)),
    el('p', { class: 'muted' }, `${STAGES[m.stage]}${leg}${m.matchday ? `, jornada ${m.matchday}` : ''} · ${status}${m.note ? `. ${m.note}` : ''}`));
  const r = v.prediction;
  if (!r) {
    card.append(notice('Sin predicción', v.error, 'bad'));
    return card;
  }
  card.append(...prediction(r, v.homeName, v.awayName).flat());
  if (v.odds && v.odds.average) {
    const o = v.odds.average;
    card.append(el('p', { class: 'muted' }, `Cuotas promedio de ${v.odds.bookmakers} casas: ${num(o.home)} / ${num(o.draw)} / ${num(o.away)}. Actualizadas: ${stamp(v.odds.updated)}${v.oddsFresh ? '' : ' (antiguas, no se usan)'}.`));
  }
  if (r.blockers.length) card.append(notice('Sin sugerencia', `${r.blockers.join('. ')}.`));
  card.append(details(r, v.homeName, v.awayName));
  return card;
}

// ---------- Secciones ----------

async function loadToday() {
  const t = await api('/api/today');
  $('#updated').textContent = `${t.live ? 'Partidos en vivo' : t.liveNote} · ${stamp(t.now)} (hora de México)`;
  const root = $('#today');
  const open = new Set([...root.querySelectorAll('article')].filter((a) => a.querySelector('details[open]')).map((a) => a.dataset.key));
  const out = [];
  for (const p of t.paused) out.push(notice('Sugerencias en pausa', p, 'bad'));
  if (!t.live) out.push(notice('No es en vivo', t.liveNote));

  const picks = t.matches.filter((v) => v.prediction && v.prediction.suggestion);
  out.push(el('h2', {}, 'Más predecibles de hoy'));
  if (!picks.length) out.push(el('p', { class: 'card' }, 'Hoy no hay sugerencias.'));
  for (const v of picks) {
    out.push(notice(`${v.homeName} vs ${v.awayName}`, suggestionText(v.prediction.suggestion), 'pick'));
  }

  out.push(el('h2', {}, 'Diferencia con el mercado'));
  const warn = 'Valor no demostrado: en la prueba final no quedó demostrado que apostar a estas diferencias dé ganancias. Revisa el ROI en Rendimiento.';
  let any = false;
  for (const v of t.matches) {
    const x = v.prediction && v.prediction.value;
    if (x) {
      any = true;
      out.push(notice(`${v.homeName} vs ${v.awayName}`,
        `${x.label}: probabilidad del modelo ${pct(x.probability)}, cuota promedio ${num(x.averageOdds)}, valor estimado ${signed(x.expectedValue)} después del margen de seguridad. `
        + `Mejor cuota: ${num(v.bestOdds)} en ${v.bestBookmaker}, a las ${time(v.odds.updated)}. Confirma que esté disponible para ti. ${x.proven ? '' : `⚠ ${warn}`}`));
    }
    for (const g of v.totalValues) {
      any = true;
      out.push(notice(`${v.homeName} vs ${v.awayName}`,
        `${g.label}: probabilidad ${pct(g.probability)}, cuota promedio ${num(g.averageOdds)}, valor estimado ${signed(g.expectedValue)}. `
        + `Mejor cuota: ${num(g.bestOdds)} en ${g.bestBookmaker}. ⚠ Valor no demostrado: no hay cuotas históricas de goles para comprobarlo.`));
    }
  }
  if (!any) out.push(el('p', { class: 'card' }, 'Hoy no hay diferencias que cumplan las reglas.'));
  out.push(el('p', { class: 'muted' }, warn));

  out.push(el('h2', {}, `Partidos de hoy (${day(t.today)})`));
  if (t.played.length) {
    out.push(el('ul', {}, t.played.map((p) => el('li', {},
      `${p.homeName} ${p.homeGoals}-${p.awayGoals} ${p.awayName}${p.provisional ? ' (provisional)' : ''}`))));
  }
  const section = (list, empty) => (list.length ? el('div', { class: 'cards' }, list.map((v) => {
    const c = matchCard(v);
    c.dataset.key = `${v.match.home}|${v.match.away}|${v.match.date}`;
    if (open.has(c.dataset.key) && c.querySelector('details')) c.querySelector('details').open = true;
    return c;
  })) : el('p', { class: 'card' }, empty));
  out.push(section(t.matches, 'Hoy no hay partidos por jugar.'));
  out.push(el('h2', {}, 'Próximos partidos'));
  out.push(section(t.upcoming, 'No hay próximos partidos publicados.'));
  root.replaceChildren(...out);
}

async function loadHistory() {
  const h = await api('/api/history');
  const kinds = { PREDICTABLE: 'Más predecibles', VALUE: 'Diferencia con el mercado' };
  const rows = h.entries.map(({ published: p, settled: s }) => [
    day(p.date), `${h.names[p.home]} vs ${h.names[p.away]}`, kinds[p.kind],
    p.type === 'WITHDRAWN' ? 'Retirada: sin sugerencia' : p.marketLabel || MARKET_LABELS[p.market] || p.market,
    p.probability === null ? '–' : pct(p.probability), p.odds === null ? '–' : num(p.odds),
    p.type === 'WITHDRAWN' ? '–' : s ? `${s.won ? '✓ Acertada' : '✗ Fallada'} (${s.homeGoals}-${s.awayGoals})` : 'Pendiente',
  ]);
  $('#history').replaceChildren(
    el('h2', {}, 'Historial de sugerencias reales'),
    el('p', { class: 'muted' }, 'Cada sugerencia se guarda antes del partido y no se puede editar. Cuenta la última versión publicada antes del inicio. Las falladas también aparecen. No incluye la simulación histórica, que está en Rendimiento.'),
    table(['Tipo', '#Cerradas', '#Aciertos', '#Acierto real', '#Acierto esperado', '#Con cuota', '#ROI'],
      h.stats.map((s) => [kinds[s.kind], String(s.settled), String(s.hits), s.settled ? pct(s.hits / s.settled, 1) : '–',
        pct(s.expected, 1), String(s.withOdds), signed(s.roi)])),
    el('p', { class: 'muted' }, 'El ROI supone 1 unidad por sugerencia a la cuota promedio y solo incluye las que tenían cuota. Con pocos casos depende mucho de la suerte.'),
    rows.length ? table(['Fecha', 'Partido', 'Tipo', 'Sugerencia', '#Probabilidad', '#Cuota', 'Resultado'], rows)
      : el('p', { class: 'card' }, 'Todavía no hay sugerencias guardadas.'));
}

const MARKET_LABELS = {
  HOME: 'Gana el local', DRAW: 'Empate', AWAY: 'Gana el visitante', HOME_OR_DRAW: 'Local o empate (1X)',
  HOME_OR_AWAY: 'Local o visitante (12)', DRAW_OR_AWAY: 'Empate o visitante (X2)',
  OVER_1_5: 'Más de 1.5 goles', UNDER_1_5: 'Menos de 1.5 goles', OVER_2_5: 'Más de 2.5 goles',
  UNDER_2_5: 'Menos de 2.5 goles', OVER_3_5: 'Más de 3.5 goles', UNDER_3_5: 'Menos de 3.5 goles',
  BTTS_YES: 'Ambos anotan: sí', BTTS_NO: 'Ambos anotan: no',
};

function calibrationChart(bins) {
  const W = 440; const H = 340; const L = 48; const B = 44; const T = 12; const R = 28;
  const x = (v) => L + v * (W - L - R);
  const y = (v) => H - B - v * (H - B - T);
  const g = svg('svg', { viewBox: `0 0 ${W} ${H}`, width: W, role: 'group', 'aria-label': 'Calibración del modelo' });
  for (const v of [0, 0.25, 0.5, 0.75, 1]) {
    g.append(svg('line', { x1: x(0), x2: x(1), y1: y(v), y2: y(v), class: 'grid' }),
      svg('text', { x: L - 8, y: y(v) + 4, 'text-anchor': 'end' }, pct(v)),
      svg('text', { x: x(v), y: H - B + 18, 'text-anchor': 'middle' }, pct(v)));
  }
  g.append(svg('line', { x1: x(0), y1: y(0), x2: x(1), y2: y(1), class: 'ideal' }),
    svg('text', { x: x(0.5), y: H - 6, 'text-anchor': 'middle' }, 'Probabilidad predicha'),
    svg('text', { x: 14, y: y(0.5), 'text-anchor': 'middle', transform: `rotate(-90 14 ${y(0.5)})` }, 'Frecuencia real'));
  for (const b of bins) {
    const hit = svg('circle', { cx: x(b.predicted), cy: y(b.observed), r: 14, class: 'hit', role: 'img' });
    g.append(svg('circle', { cx: x(b.predicted), cy: y(b.observed), r: 5, class: 'dot' }),
      tip(hit, `${pct(b.observed, 1)} real`, `Predicho ${pct(b.predicted, 1)} en ${b.count} probabilidades`));
  }
  return g;
}

function conclusions(r) {
  const diff = (name) => r.comparisons.find((c) => c.reference === name).difference;
  const f = diff('Frecuencia histórica');
  const m = diff('Mercado (modelo sin cuotas)');
  return [
    f.high < 0 ? 'El modelo superó a la frecuencia histórica.' : 'La ventaja del modelo sobre la frecuencia histórica no quedó demostrada.',
    m.low > 0 ? 'Las cuotas del mercado predijeron mejor que el modelo.' : m.high < 0 ? 'El modelo predijo mejor que las cuotas del mercado.' : 'No quedó demostrada una diferencia con el mercado.',
    r.valueProven ? 'El intervalo del ROI simulado fue positivo, pero no garantiza ganancias.'
      : `El valor frente a las cuotas no quedó demostrado (ROI simulado: ${signed(r.value.roi.mean)}).`,
  ].join(' ');
}

async function loadPerformance() {
  const r = await api('/api/performance');
  const m = r.models[r.chosen];
  const tile = (value, label) => el('div', { class: 'tile' }, el('b', {}, value), label);
  const row = (name, x, chosen) => ({ chosen, cells: [name, num(x.logLoss, 4), num(x.rps, 4), num(x.brier, 4), pct(x.accuracy, 1), num(x.macroF1, 3), num(x.ece, 3)] });
  const compare = r.comparisons.map((c) => {
    const d = c.difference;
    const verdict = d.high < 0 ? '✓ Nuestro modelo fue mejor' : d.low > 0 ? '✗ La referencia fue mejor' : 'Sin diferencia demostrada';
    return [c.reference, num(d.mean, 4), `${num(d.low, 4)} a ${num(d.high, 4)}`, String(c.n), verdict];
  });
  const outcomes = ['Local', 'Empate', 'Visitante'];
  const groups = (o, names) => Object.entries(o).map(([k, g]) => [names[k] || k, String(g.n), num(g.logLoss, 4), pct(g.accuracy, 1)]);
  const names = await teamNames();
  $('#performance').replaceChildren(
    el('h2', {}, 'Prueba final'),
    el('p', {}, `${r.n} partidos de Clausura 2026 y Apertura 2026, que no se usaron para elegir la configuración. Se ejecutó una sola vez (${stamp(r.runAt)}).`),
    notice('Qué demuestra la prueba', conclusions(r), 'bad'),
    el('div', { class: 'tiles' },
      tile(pct(m.accuracy, 1), `Acierto (siempre local: ${pct(r.alwaysHomeAccuracy, 1)})`),
      tile(num(m.logLoss, 4), `Log loss (mercado: ${num(r.market.logLoss, 4)})`),
      tile(signed(r.value.roi.mean), `ROI simulado, IC 95%: ${signed(r.value.roi.low)} a ${signed(r.value.roi.high)}`),
      tile(String(r.value.worstStreak), `Peor racha sin acertar, en ${r.value.bets} apuestas (${r.value.wins} ganadas)`)),
    el('p', { class: 'muted' }, 'El ROI usa la cuota promedio de cierre y 1 unidad por apuesta. No es la cuota que se habría conseguido en vivo.'),
    el('h3', {}, 'Modelos y referencias'),
    el('p', { class: 'muted' }, 'En log loss, RPS, Brier y ECE, menos es mejor. En acierto y F1, más es mejor.'),
    table(['Modelo', '#Log loss', '#RPS', '#Brier', '#Acierto', '#F1', '#ECE'], [
      ...Object.entries(r.models).map(([k, x]) => row(`${MODELS[k] || k}${k === r.chosen ? ' (elegido)' : ''}`, x, k === r.chosen)),
      row('Mercado (cuotas sin margen)', r.market), row('Modelo elegido + cuotas', r.withOdds)]),
    el('h3', {}, 'Diferencia de log loss (negativa = nuestro modelo es mejor)'),
    table(['Referencia', '#Diferencia', '#IC 95%', '#Partidos', 'Conclusión'], compare),
    el('h3', {}, 'Sugerencias por tipo'),
    table(['Tipo', 'Estado', '#Validación', '#Prueba', '#Casos (prueba)', '#Lo normal (prueba)'], Object.entries(r.rules).map(([k, x]) => [
      FAMILIES[k], RULES[x.status], pct(x.validation.hits / x.validation.cases, 1),
      pct(x.test.hits / x.test.cases, 1), String(x.test.cases), pct(x.test.baseRate, 1)])),
    el('h3', {}, 'Calibración del modelo elegido'),
    el('p', { class: 'muted' }, 'Un punto sobre la diagonal indica que la probabilidad predicha coincide con lo que ocurrió.'),
    calibrationChart(m.calibration),
    el('details', {}, el('summary', {}, 'Ver la calibración en una tabla'),
      table(['#Predicha', '#Real', '#Cantidad'], m.calibration.map((b) => [pct(b.predicted, 1), pct(b.observed, 1), String(b.count)]))),
    el('h3', {}, 'Matriz de confusión'),
    table(['Resultado real', '#Predijo local', '#Predijo empate', '#Predijo visitante'],
      m.confusion.map((c, i) => [outcomes[i], ...c.map(String)])),
    el('h3', {}, 'Por torneo y fase'),
    table(['Grupo', '#Partidos', '#Log loss', '#Acierto'], [
      ...groups(r.byTournament, { '2026-C': 'Clausura 2026', '2026-A': 'Apertura 2026' }), ...groups(r.byStage, STAGES)]),
    el('h3', {}, 'Goles (error Brier: menos es mejor)'),
    table(['Mercado', '#Dixon-Coles', '#Ajustado al 1X2', '#Frecuencia normal'],
      Object.entries(r.goals.brierRawAdjustedBase).map(([k, v]) => [k, ...v.map((z) => num(z, 4))])),
    el('details', {}, el('summary', {}, 'Ver las predicciones de la prueba'),
      table(['Fecha', 'Partido', '#Local', '#Empate', '#Visitante', '#Marcador'], r.predictions.map((p) => [
        p.date, `${names[p.home] || p.home} vs ${names[p.away] || p.away}`, ...p.probabilities.map((v) => pct(v)), `${p.homeGoals}-${p.awayGoals}`]))));
}

async function loadData() {
  const d = await api('/api/data');
  const q = d.quality;
  const s = d.status;
  const tile = (value, label) => el('div', { class: 'tile' }, el('b', {}, value), label);
  const csv = (title, rows) => el('details', {}, el('summary', {}, `${title} (${Math.max(0, rows.length - 1)})`),
    rows.length > 1 ? table(rows[0], rows.slice(1)) : el('p', {}, 'Ninguno.'));
  const single = (q && q.byConfidence.SINGLE_SOURCE) || 0;
  $('#data').replaceChildren(
    el('h2', {}, 'Datos y automatización'),
    d.running ? notice('', 'Hay una actualización en curso.') : '',
    !q ? '' : el('div', { class: 'tiles' },
      tile(String(Object.values(q.byConfidence).reduce((a, b) => a + b, 0)), 'Partidos aceptados'),
      tile(String(q.byConfidence.CONFIRMED || 0), 'Confirmados por dos o más fuentes'),
      tile(String(single), 'Con una sola fuente'),
      tile(`${q.acceptedA}/${q.totalA}`, 'Cobertura de football-data')),
    el('div', { class: 'tiles' },
      tile(d.credits ? `${d.credits.used} de ${d.creditLimit}` : '–', d.hasApiKey ? `Créditos usados (límite propio; consulta: ${stamp(d.credits && d.credits.updatedAt)})` : 'Sin clave de The Odds API'),
      tile(d.model.dataEnd, `Datos del modelo ${d.model.version}`),
      tile(stamp(d.model.trainedAt), 'Último entrenamiento')),
    s ? el('div', { class: 'card' },
      el('h3', {}, `Última actualización completa: ${stamp(s.finishedAt)}`),
      el('p', {}, s.qualityPassed ? '✓ Control de calidad aprobado' : `✗ Control de calidad no aprobado. ${s.problems.join('. ')}`),
      el('p', {}, `Modelo: ${s.retrain}`),
      s.error && notice('Error', s.error, 'bad'),
      table(['Fuente', 'Estado', 'Detalle', 'Última descarga correcta'], Object.entries(s.sources).map(([k, v]) => [
        k, v.ok ? '✓ Correcta' : '✗ Con error', v.detail, stamp(s.lastOk[k])])))
      : notice('', 'Todavía no se ha hecho una actualización completa.'),
    !q ? '' : el('details', {}, el('summary', {}, 'Cobertura por torneo'),
      table(['Torneo', '#Aceptados', '#En football-data'], Object.entries(q.byTournament).map(([k, v]) => [k, String(v.accepted), String(v.inA)]))),
    csv('Partidos rechazados', d.rejected),
    csv('Conflictos resueltos por mayoría', d.conflicts));
}

// ---------- Predicción manual ----------

let teamCache = null;
async function teamNames() {
  if (!teamCache) teamCache = await api('/api/teams');
  return Object.fromEntries(teamCache.map((t) => [t.id, t.name]));
}

function formFields() {
  const f = $('#form');
  const two = ['QUARTERFINAL', 'SEMIFINAL', 'FINAL'].includes(f.stage.value);
  const visible = { regular: f.stage.value === 'REGULAR', legs: two, second: two && f.leg.value === '2' };
  for (const n of f.querySelectorAll('[data-for]')) n.hidden = !visible[n.dataset.for];
}

async function loadManual() {
  const f = $('#form');
  if (f.home.options.length) return;
  await teamNames();
  for (const s of [f.home, f.away]) s.append(...teamCache.map((t) => el('option', { value: t.id }, t.name)));
  f.away.selectedIndex = 1;
  const tomorrow = new Date(Date.now() + 86400000);
  f.date.value = new Intl.DateTimeFormat('en-CA', { timeZone: ZONE }).format(tomorrow);
  formFields();
}

async function submitManual(e) {
  e.preventDefault();
  const f = e.target;
  const body = {};
  for (const input of f.elements) {
    const label = input.closest('label');
    if (!input.name || input.value === '' || (label && label.hidden)) continue;
    body[input.name] = input.type === 'number' ? Number(input.value) : input.value;
  }
  if (body.leg) body.leg = Number(body.leg);
  const out = $('#manual-result');
  try {
    const r = await api('/api/predict', body);
    const names = await teamNames();
    const home = names[r.home];
    const away = names[r.away];
    out.replaceChildren(el('article', { class: 'card' }, el('p', { class: 'teams' }, `${home} vs ${away}`),
      ...prediction(r, home, away).flat(),
      r.suggestion && notice('Cumple las reglas', suggestionText(r.suggestion), 'pick'),
      r.value && notice('Diferencia con el mercado', `${r.value.label}: valor estimado ${signed(r.value.expectedValue)}. ${r.value.proven ? '' : '⚠ Valor no demostrado.'}`),
      r.blockers.length ? notice('Sin sugerencia', `${r.blockers.join('. ')}.`) : null,
      details(r, home, away)));
  } catch (err) {
    out.replaceChildren(notice('No se pudo predecir', err.message, 'bad'));
  }
}

// ---------- Navegación ----------

const LOADERS = { today: loadToday, manual: loadManual, history: loadHistory, performance: loadPerformance, data: loadData };
let current = 'today';

async function show(tab) {
  current = tab;
  $('#tip').hidden = true;
  for (const s of document.querySelectorAll('main > section')) s.hidden = s.id !== tab;
  for (const b of document.querySelectorAll('nav button')) {
    if (b.dataset.tab === tab) b.setAttribute('aria-current', 'page');
    else b.removeAttribute('aria-current');
  }
  await reload();
}

async function reload() {
  const tab = current;
  try {
    await LOADERS[tab]();
    if (!$('#message').dataset.keep) $('#message').hidden = true;
  } catch (err) {
    message(err.message);
  }
}

function message(text, keep = false) {
  const m = $('#message');
  m.textContent = text;
  m.hidden = false;
  if (keep) m.dataset.keep = '1';
  else delete m.dataset.keep;
}

async function update() {
  const b = $('#refresh');
  b.disabled = true;
  try {
    const r = await api('/api/update', {});
    message(`${r.message}. Puede tardar unos minutos.`, true);
    for (;;) {
      await new Promise((ok) => { setTimeout(ok, 3000); });
      if (!(await api('/api/status')).running) break;
    }
    message('Actualización terminada. Revisa el resultado en Datos.', true);
    await reload();
  } catch (err) {
    message(err.message, true);
  } finally {
    b.disabled = false;
  }
}

for (const b of document.querySelectorAll('nav button')) {
  b.addEventListener('click', () => {
    delete $('#message').dataset.keep;
    location.hash = b.dataset.tab;
  });
}
$('#refresh').addEventListener('click', update);
$('#form').addEventListener('submit', submitManual);
$('#form').addEventListener('change', formFields);
// La página se actualiza sola. La predicción manual no cambia mientras se usa.
setInterval(() => { if (current === 'today' || current === 'data') reload(); }, 60000);
const fromHash = () => show(Object.hasOwn(LOADERS, location.hash.slice(1)) ? location.hash.slice(1) : 'today');
addEventListener('hashchange', fromHash);
fromHash();
