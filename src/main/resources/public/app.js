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
  REGULAR: 'Fase regular', PLAYIN: 'Play-in', QUARTERFINAL: 'Cuartos de final', SEMIFINAL: 'Semifinal',
  FINAL: 'Final', UNKNOWN: 'Fase por confirmar',
};
const SHORT = { REGULAR: 'Regular', PLAYIN: 'Play-in', QUARTERFINAL: 'Cuartos', SEMIFINAL: 'Semifinal', FINAL: 'Final', UNKNOWN: '' };
const FAMILIES = {
  RESULT: 'Resultado (1X2)', DOUBLE_CHANCE: 'Doble oportunidad', GOALS: 'Más/menos goles', BTTS: 'Ambos anotan',
};
const RULES = { ACTIVE: 'Activa', EXPERIMENTAL: 'Experimental', DISABLED: 'Desactivada' };
const MARKETS = {
  HOME: 'Gana el local', DRAW: 'Empate', AWAY: 'Gana el visitante', HOME_OR_DRAW: 'Local o empate (1X)',
  HOME_OR_AWAY: 'Local o visitante (12)', DRAW_OR_AWAY: 'Empate o visitante (X2)',
  OVER_1_5: 'Más de 1.5 goles', UNDER_1_5: 'Menos de 1.5 goles', OVER_2_5: 'Más de 2.5 goles',
  UNDER_2_5: 'Menos de 2.5 goles', OVER_3_5: 'Más de 3.5 goles', UNDER_3_5: 'Menos de 3.5 goles',
  BTTS_YES: 'Ambos anotan: sí', BTTS_NO: 'Ambos anotan: no',
};

// ---------- Utilidades ----------

const clean = (list) => list.flat(Infinity).filter((c) => c !== null && c !== undefined && c !== false);
const fill = (root, ...children) => root.replaceChildren(...clean(children));
function el(tag, attrs = {}, ...children) {
  const n = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v === null || v === undefined || v === false) continue;
    if (k === 'class') n.className = v;
    else n.setAttribute(k, v === true ? '' : v);
  }
  n.append(...clean(children));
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
const dateText = (iso, opts) => new Intl.DateTimeFormat('es-MX', { ...opts, timeZone: 'UTC' }).format(new Date(`${iso}T12:00:00Z`));
const upper = (s) => s.charAt(0).toUpperCase() + s.slice(1);
const shortDay = (iso) => dateText(iso, { day: 'numeric', month: 'short' });
const longDay = (iso) => upper(dateText(iso, { weekday: 'long', day: 'numeric', month: 'long' }));
const fullDay = (iso) => dateText(iso, { day: 'numeric', month: 'short', year: 'numeric' });
const time = (iso) => new Intl.DateTimeFormat('es-MX', { hour: '2-digit', minute: '2-digit', hourCycle: 'h23', timeZone: ZONE })
  .format(new Date(iso));
const stamp = (iso) => (iso ? `${new Intl.DateTimeFormat('es-MX', { dateStyle: 'medium', timeZone: ZONE })
  .format(new Date(iso))}, ${time(iso)}` : 'nunca');
const tournament = (id) => (id ? `${id.endsWith('-A') ? 'Apertura' : 'Clausura'} ${id.slice(0, 4)}` : '');
const stageText = (m) => `${STAGES[m.stage]}${m.leg === 1 ? ', ida' : m.leg === 2 ? ', vuelta' : ''}`;

async function api(path, body) {
  const opts = body === undefined ? {} : {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  };
  const r = await fetch(path, opts);
  const data = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(data.error || data.title || `Error ${r.status}`);
  return data;
}

// ---------- Equipos ----------

let teamList = [];
let teams = {};
async function loadTeams() {
  if (teamList.length) return;
  teamList = await api('/api/teams');
  teams = Object.fromEntries(teamList.map((t) => [t.id, t]));
}
const team = (id) => teams[id] || { id, name: id, abbr: id.slice(0, 3).toUpperCase(), color1: '#888888', color2: '#ffffff' };

/** Playera genérica con los colores del equipo. No reproduce escudos ni uniformes oficiales. */
function kit(id) {
  const t = team(id);
  const s = svg('svg', { viewBox: '0 0 24 24', class: 'kit', 'aria-hidden': 'true' });
  s.append(
    svg('path', { d: 'M8 3 2 6.5 4 11l3-1.2V6z', fill: t.color2 }),
    svg('path', { d: 'm16 3 6 3.5L20 11l-3-1.2V6z', fill: t.color2 }),
    svg('path', { d: 'M8 3c1 2 7 2 8 0l1 1v17H7V4z', fill: t.color1 }),
  );
  return s;
}

// ---------- Piezas comunes ----------

function table(headers, rows, cls) {
  // Los encabezados que empiezan con # son columnas numéricas.
  const numeric = headers.map((h) => h.startsWith('#'));
  return el('div', { class: 'scroll' }, el('table', { class: cls },
    el('thead', {}, el('tr', {}, headers.map((h, i) => el('th', { class: numeric[i] && 'n', scope: 'col' }, h.replace('#', ''))))),
    el('tbody', {}, rows.map((r) => el('tr', { class: r.chosen && 'chosen' },
      (r.cells || r).map((c, i) => el('td', { class: numeric[i] && 'n' }, c)))))));
}
const section = (title, ...children) => el('section', { class: 'block' }, el('h2', {}, title), children);
const flag = (title, text) => el('div', { class: 'flag' }, title && el('strong', {}, title), text);
const head = (title, text) => el('div', { class: 'page-head' }, el('h1', {}, title), text && el('p', {}, text));
const figure = (value, label) => el('div', {}, el('b', { class: 'num' }, value), el('span', {}, label));

/** Información al pasar el cursor o usar el teclado. */
function tip(node, value, label) {
  node.setAttribute('data-tip', '');
  node.setAttribute('tabindex', '0');
  node.setAttribute('aria-label', `${label}: ${value}`);
  const box = $('#tip');
  const show = (x, y) => {
    fill(box, el('b', {}, value), label);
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

function outcome(p, home, away) {
  const items = [['home', team(home).name, p[0]], ['draw', 'Empate', p[1]], ['away', team(away).name, p[2]]];
  const bar = el('div', { class: 'bar', role: 'group', 'aria-label': 'Probabilidades del resultado' });
  for (const [cls, label, v] of items) {
    const s = el('span', { class: cls, role: 'img' });
    s.style.flexGrow = String(v);
    s.style.flexBasis = '0';
    bar.append(tip(s, pct(v, 1), label));
  }
  return [
    el('div', { class: 'odds' }, items.map(([cls, label, v]) => el('div', {},
      el('b', { class: 'num' }, pct(v)), el('span', {}, el('i', { class: cls }), label)))),
    bar,
  ];
}

/** G, E o P desde el punto de vista de un equipo. */
function letter(r, id) {
  const diff = r.home === id ? r.homeGoals - r.awayGoals : r.awayGoals - r.homeGoals;
  return diff > 0 ? 'G' : diff < 0 ? 'P' : 'E';
}
const LETTERS = { G: 'Ganado', E: 'Empatado', P: 'Perdido' };
const badge = (l) => el('span', { class: `g ${l}`, title: LETTERS[l] }, l);
const form = (letters) => el('span', { class: 'form' }, letters.map(badge));
/** Racha del partido más antiguo al más reciente. */
const formOf = (results, id) => form(results.map((r) => letter(r, id)).reverse());

function resultRow(r, id) {
  const note = `${fullDay(r.date)}${r.stage === 'REGULAR' ? '' : `, ${SHORT[r.stage].toLowerCase()}`}${r.extraTime ? ', a 90 min (hubo prórroga)' : ''}`;
  if (!id) {
    return el('div', { class: 'score' }, el('span', {}, team(r.home).name, kit(r.home)),
      el('b', { class: 'num' }, `${r.homeGoals}-${r.awayGoals}`),
      el('span', {}, kit(r.away), team(r.away).name), el('small', {}, note));
  }
  const rival = r.home === id ? r.away : r.home;
  const own = r.home === id ? `${r.homeGoals}-${r.awayGoals}` : `${r.awayGoals}-${r.homeGoals}`;
  return el('div', { class: 'res' }, badge(letter(r, id)),
    el('span', {}, `${r.home === id ? 'vs' : 'en casa de'} ${team(rival).name}`, el('small', {}, note)),
    el('b', { class: 'num' }, own));
}

function heatmap(r) {
  const max = Math.max(...r.grid.flat());
  const goals = [0, 1, 2, 3, 4, 5];
  return [
    el('p', { class: 'axis muted' }, kit(r.home), `Filas: goles de ${team(r.home).name}. `, kit(r.away), `Columnas: ${team(r.away).name}.`),
    el('div', { class: 'scroll' }, el('table', { class: 'heat' },
      el('thead', {}, el('tr', {}, el('th', {}), goals.map((g) => el('th', { scope: 'col' }, String(g))))),
      el('tbody', {}, r.grid.map((line, h) => el('tr', {}, el('th', { scope: 'row' }, String(h)), line.map((v, a) => {
        const td = el('td', {}, pct(v, v < 0.1 ? 1 : 0));
        td.style.backgroundColor = `rgb(var(--heat) / ${(0.05 + 0.5 * (v / max)).toFixed(2)})`;
        return tip(td, pct(v, 1), `${team(r.home).name} ${h}-${a} ${team(r.away).name}`);
      })))))),
  ];
}

const TAPE = [
  ['elo_home', 'elo_away', 'Elo', 0, 1],
  ['form_pts10_home', 'form_pts10_away', 'Puntos por partido, últimos 10', 1, 1],
  ['form_gf10_home', 'form_gf10_away', 'Goles a favor por partido, últimos 10', 1, 1],
  ['form_ga10_home', 'form_ga10_away', 'Goles en contra por partido, últimos 10', 1, -1],
  ['venue_pts_home', 'venue_pts_away', 'Puntos por partido: local en casa y visitante fuera', 1, 1],
  ['rest_days_home', 'rest_days_away', 'Días desde su último partido de liga (máx. 21)', 0, 0],
];
function tape(r) {
  const f = r.features;
  return el('table', { class: 'tape' },
    el('thead', {}, el('tr', {}, el('td', {}, team(r.home).abbr), el('th', {}), el('td', {}, team(r.away).abbr))),
    el('tbody', {}, TAPE.filter(([h, a]) => Number.isFinite(f[h]) && Number.isFinite(f[a])).map(([h, a, label, d, better]) => {
      // Se compara con los decimales que se muestran: 1.5 y 1.5 son iguales.
      const x = Number(f[h].toFixed(d));
      const y = Number(f[a].toFixed(d));
      return el('tr', {}, el('td', { class: better * (x - y) > 0 && 'best' }, num(f[h], d)), el('th', { scope: 'row' }, label),
        el('td', { class: better * (y - x) > 0 && 'best' }, num(f[a], d)));
    })));
}

function suggestion(s, title) {
  return el('div', { class: 'entry' },
    title && el('p', { class: 'muted' }, title),
    el('h3', {}, s.label),
    el('div', { class: 'facts' },
      el('div', {}, el('b', { class: 'num' }, pct(s.probability)), el('span', {}, 'Probabilidad')),
      el('div', {}, el('b', { class: 'num' }, pct(s.baseRate)), el('span', {}, 'Lo normal')),
      el('div', {}, el('b', { class: 'num' }, num(s.fairOdds)), el('span', {}, 'Cuota mínima justa'))),
    el('p', {}, `Este tipo acertó ${pct(s.historyRate, 1)} en ${s.historyCases} casos de la prueba; lo normal era ${pct(s.historyBase, 1)}. La cuota mínima no incluye margen de seguridad.`),
    s.advantageProven ? el('p', { class: 'muted' }, 'Superar lo normal no garantiza ganancias: depende de la cuota.')
      : flag('Ventaja no demostrada', 'En la prueba no se comprobó que este tipo supere lo normal.'));
}

const NO_VALUE = 'La prueba final no demostró que estas apuestas den ganancias.';
function valueEntry(v, title) {
  const out = [];
  const x = v.prediction && v.prediction.value;
  if (x) {
    out.push(el('div', { class: 'entry' }, title && el('p', { class: 'muted' }, title), el('h3', {}, x.label),
      el('p', {}, `Modelo: ${pct(x.probability)}. Cuota promedio: ${num(x.averageOdds)}. Valor estimado con margen de seguridad: ${signed(x.expectedValue)}.`),
      v.bestBookmaker && el('p', {}, `Mejor cuota: ${num(v.bestOdds)} en ${v.bestBookmaker}, con datos de las ${time(v.odds.updated)}. Confirma que esté disponible para ti.`),
      x.proven ? null : flag('Valor no demostrado', NO_VALUE)));
  }
  for (const g of v.totalValues || []) {
    out.push(el('div', { class: 'entry' }, title && el('p', { class: 'muted' }, title), el('h3', {}, g.label),
      el('p', {}, `Modelo: ${pct(g.probability)}. Cuota promedio: ${num(g.averageOdds)}. Valor estimado con margen de seguridad: ${signed(g.expectedValue)}. Mejor cuota: ${num(g.bestOdds)} en ${g.bestBookmaker}. Confirma que esté disponible para ti.`),
      flag('Valor no demostrado', 'No hay cuotas históricas de goles para comprobarlo.')));
  }
  return out;
}

function analysis(r) {
  return [
    section('Marcador exacto', heatmap(r)),
    section('Mercados', table(['Opción', '#Probabilidad', '#Lo normal', '#Cuota mínima justa'],
      r.markets.map((m) => [m.label, pct(m.probability), pct(m.baseRate), num(m.fairOdds)]))),
    section('Qué dice cada modelo', table(['Modelo', '#Local', '#Empate', '#Visitante'],
      Object.entries(r.models).map(([k, p]) => [MODELS[k] || k, ...p.map((v) => pct(v))])),
    el('details', {}, el('summary', {}, 'Todas las variables del partido'),
      el('p', { class: 'muted small' }, 'Datos disponibles antes del partido. El modelo elegido usa solo una parte, y no indican causas.'),
      table(['Variable', '#Valor'], Object.entries(r.features).map(([k, v]) => [k, v === null ? 'sin dato' : num(v, 3)]))),
    el('p', { class: 'muted small' }, `Modelo ${r.modelVersion}. Incluye resultados hasta el ${fullDay(r.dataEnd)}.`)),
  ];
}

const basis = (r) => (r.usesOdds ? 'Combina el modelo con cuotas recientes, que no son las de cierre con las que se entrenó.' : 'Calculado solo con el modelo, sin cuotas.');

/** Avisos sobre el modelo: se muestran una vez por página. */
const warnings = (r) => r.warnings.map((w) => flag('', `${w}.`));

// ---------- Partidos ----------

let today = null;
const matchId = (m) => `${m.home}_${m.away}_${m.date}`;
const allMatches = () => [...today.matches, ...today.upcoming];
const unconfirmed = (m) => m.status !== 'CONFIRMED';

async function fetchToday() {
  today = await api('/api/today');
  renderTicker();
}

function renderTicker() {
  const line = (id, value, lost) => el('div', { class: lost && 'lost' }, kit(id),
    el('span', { title: team(id).name }, team(id).abbr), value !== null && el('b', { class: 'num' }, String(value)));
  const results = today.recent.slice(0, 6).reverse().map((r) => el('div', { class: 'tick' },
    el('small', {}, `${shortDay(r.date)} · ${r.extraTime ? '90 min' : SHORT[r.stage] || 'Final'}`),
    line(r.home, r.homeGoals, r.homeGoals < r.awayGoals), line(r.away, r.awayGoals, r.awayGoals < r.homeGoals)));
  const next = allMatches().slice(0, 4).map(({ match: m }) => el('a', { class: 'tick next', href: `#match/${matchId(m)}` },
    el('small', {}, `${shortDay(m.date)} · ${unconfirmed(m) || !m.kickoff ? 'por confirmar' : time(m.kickoff)}`),
    line(m.home, null), line(m.away, null)));
  fill($('#ticker'), results, next);
}

function scoreboard(v, level, link) {
  const m = v.match;
  const r = v.prediction;
  const side = (id, results) => el('div', { class: 'side' }, kit(id),
    el('div', {}, el(level, {}, team(id).name), results.length > 0 && el('span', { class: 'muted' }, 'Racha ', formOf(results, id))));
  return el('article', { class: 'lead' }, el('div', { class: 'lead-in' },
    el('div', { class: 'lead-meta' },
      el('span', {}, `${tournament(m.tournament)} · ${stageText(m)}${m.matchday ? `, jornada ${m.matchday}` : ''}`),
      el('span', { class: 'muted' }, unconfirmed(m) ? `Horario por confirmar${m.note ? `. ${m.note}` : ''}` : 'Horario confirmado, centro de México')),
    el('div', { class: 'versus' }, side(m.home, v.context.home),
      el('div', { class: 'when' }, el('b', { class: 'num' }, m.kickoff ? time(m.kickoff) : '--:--'), el('span', {}, longDay(m.date))),
      side(m.away, v.context.away)),
    r ? outcome(r.shown, m.home, m.away) : flag('Sin pronóstico', v.error),
    el('div', { class: 'lead-foot' },
      r && el('span', { class: 'muted' }, `Marcador más probable: ${r.scores[0].home}-${r.scores[0].away} (${pct(r.scores[0].probability)}). Goles esperados: ${num(r.expectedHome, 1)} - ${num(r.expectedAway, 1)}.`),
      link && el('a', { class: 'more', href: `#match/${matchId(m)}` }, 'Ver el análisis del partido'))));
}

function fixtures(list) {
  const days = [...new Set(list.map((v) => v.match.date))];
  return el('div', { class: 'fixtures' }, days.map((d) => [
    el('div', { class: 'fx-head' }, el('b', {}, longDay(d)), el('span', {}, 'Local'), el('span', {}, 'Empate'),
      el('span', {}, 'Visita'), el('span', { class: 'goals' }, 'Goles esp.')),
    list.filter((v) => v.match.date === d).map((v) => {
      const m = v.match;
      const p = v.prediction && v.prediction.shown;
      const best = p ? p.indexOf(Math.max(...p)) : -1;
      const cells = [0, 1, 2].map((i) => {
        const c = el('span', { class: i === best ? 'num top' : 'num' }, p ? pct(p[i]) : '–');
        if (i === best) c.style.setProperty('--pick', `var(--${['home', 'draw', 'away'][i]})`);
        return c;
      });
      return el('a', { class: 'fx', href: `#match/${matchId(m)}` },
        el('span', { class: 'fx-time' }, el('b', { class: 'num' }, m.kickoff ? time(m.kickoff) : '--:--'),
          unconfirmed(m) && el('small', { class: 'muted' }, 'Por conf.')),
        el('div', { class: 'fx-teams' }, el('div', {}, kit(m.home), team(m.home).name), el('div', {}, kit(m.away), team(m.away).name),
          el('small', {}, stageText(m))),
        cells,
        el('span', { class: 'num goals' }, v.prediction ? `${num(v.prediction.expectedHome, 1)}-${num(v.prediction.expectedAway, 1)}` : '–'));
    }),
  ]));
}

async function modelBox() {
  let r;
  try {
    r = await api('/api/performance');
  } catch (e) {
    return null; // Aún no hay prueba final: el resto de la página funciona igual.
  }
  const rows = [['Mercado', r.market.accuracy], ['Modelo + cuotas', r.withOdds.accuracy],
    ['Modelo', r.models[r.chosen].accuracy, true], ['Siempre local', r.alwaysHomeAccuracy]];
  return section('Aciertos en la prueba',
    rows.map(([label, v, main]) => {
      const b = el('div', {});
      b.style.width = pct(v, 1);
      return el('div', { class: main ? 'hbar main' : 'hbar' }, el('span', {}, label), el('span', {}, b), el('b', { class: 'num' }, pct(v, 1)));
    }),
    el('p', { class: 'small muted' }, `${r.n} partidos de 2026. Resultado a 90 minutos.`),
    el('p', { class: 'small' }, conclusions(r), ' ', el('a', { href: '#performance' }, 'Ver resultados')));
}

async function loadToday() {
  await fetchToday();
  const t = today;
  const list = allMatches();
  const name = (v) => `${team(v.match.home).name} vs ${team(v.match.away).name}`;
  const picks = t.matches.filter((v) => v.prediction && v.prediction.suggestion);
  const values = t.matches.flatMap((v) => valueEntry(v, name(v)));
  const box = await modelBox();
  fill($('#today'),
    list.length ? scoreboard(list[0], 'h1', true) : head('Partidos', 'No hay próximos partidos publicados.'),
    el('div', { class: 'cols' },
      el('div', {},
        section('Partidos de hoy',
          t.played.map((p) => el('div', { class: 'res' }, el('span', {}), el('span', {}, `${p.homeName} vs ${p.awayName}`,
            p.provisional && el('small', {}, 'Marcador provisional')), el('b', { class: 'num' }, `${p.homeGoals}-${p.awayGoals}`))),
          t.matches.length ? fixtures(t.matches)
            : el('p', { class: 'empty' }, `${longDay(t.today)}: ${t.played.length ? 'no quedan partidos por jugar.' : 'no hay partidos.'}`)),
        t.upcoming.length > 0 && section('Próximos partidos', fixtures(t.upcoming)),
        section('Últimos resultados', t.recent.slice(0, 6).map((r) => resultRow(r)))),
      el('aside', {},
        t.paused.length > 0 && section('Sugerencias en pausa', t.paused.map((p) => flag('', p))),
        section('Más predecibles de hoy', picks.length ? picks.map((v) => suggestion(v.prediction.suggestion, name(v)))
          : el('p', { class: 'empty' }, 'Hoy no hay sugerencias.')),
        section('Diferencia con el mercado', values.length ? values
          : el('p', { class: 'empty' }, 'Hoy ninguna cuota cumple las reglas.'),
        el('p', { class: 'small muted' }, NO_VALUE)),
        box,
        el('p', { class: 'small muted block' }, `${t.live ? 'Calendario conectado a The Odds API.' : `${t.liveNote}.`} Consultado: ${stamp(t.now)}, centro de México.`))));
}

async function loadMatch(id) {
  await fetchToday();
  const v = allMatches().find((x) => matchId(x.match) === id);
  const root = $('#match');
  const back = el('a', { class: 'crumb', href: '#today' }, 'Todos los partidos');
  if (!v) {
    fill(root, back, head('Partido no disponible', 'Es posible que ya haya empezado o que haya cambiado de fecha.'));
    return;
  }
  const m = v.match;
  const r = v.prediction;
  const c = v.context;
  const o = v.odds && v.odds.average;
  const values = valueEntry(v);
  const last = (key, results) => el('div', {}, el('h3', {}, team(key).name),
    results.length ? results.map((x) => resultRow(x, key)) : el('p', { class: 'empty' }, 'Sin partidos registrados.'));
  fill(root, back, scoreboard(v, 'h1', false),
    el('div', { class: 'cols' },
      el('div', {},
        r && section('Comparativa', tape(r)),
        section('Últimos 5 partidos', el('div', { class: 'duo' }, last(m.home, c.home), last(m.away, c.away))),
        r && analysis(r)),
      el('aside', {},
        section('Sugerencia',
          r && r.suggestion && suggestion(r.suggestion),
          r && r.otherSuggestions.length > 0 && el('p', { class: 'small' }, `También cumplen las reglas: ${r.otherSuggestions.map((s) => `${s.label} (${pct(s.probability)})${s.advantageProven ? '' : ', ventaja no demostrada'}`).join('; ')}.`),
          (!r || !r.suggestion) && el('p', { class: 'empty' }, 'No hay sugerencia para este partido.'),
          r && r.blockers.map((b) => flag('', `${b}.`))),
        values.length > 0 && section('Diferencia con el mercado', values),
        o && section('Cuotas promedio', table(['#Local', '#Empate', '#Visitante'], [[num(o.home), num(o.draw), num(o.away)]]),
          el('p', { class: 'small muted' }, `${v.odds.bookmakers} casas. Actualizadas: ${stamp(v.odds.updated)}${v.oddsFresh ? '' : '. Tienen más de 2 horas y no se usan'}.`)),
        section('Enfrentamientos recientes', c.headToHead.length ? c.headToHead.map((x) => resultRow(x))
          : el('p', { class: 'empty' }, 'Sin enfrentamientos registrados.')),
        r && section('Sobre este pronóstico', el('p', { class: 'small' }, basis(r)), warnings(r)))));
}

// ---------- Tabla ----------

async function loadTable() {
  const s = await api('/api/standings');
  if (!s.rows.length) {
    fill($('#table'), head('Tabla general', 'Todavía no hay partidos de fase regular.'));
    return;
  }
  const cols = [['', ''], ['Equipo', ''], ['JJ', 'n'], ['G', 'n opt'], ['E', 'n opt'], ['P', 'n opt'], ['GF', 'n opt'], ['GC', 'n opt'],
    ['DG', 'n'], ['Pts', 'n'], ['Racha', 'opt']];
  fill($('#table'), head('Tabla general', `${tournament(s.tournament)}, fase regular. Incluye partidos hasta el ${fullDay(s.updated)}.`),
    el('div', { class: 'scroll' }, el('table', { class: 'standings' },
      el('thead', {}, el('tr', {}, cols.map(([h, cls]) => el('th', { class: cls, scope: 'col' }, h)))),
      el('tbody', {}, s.rows.map((r) => {
        const dg = r.goalsFor - r.goalsAgainst;
        return el('tr', {}, el('td', { class: 'pos' }, String(r.position)),
          el('td', {}, el('span', { class: 'team' }, kit(r.team), team(r.team).name)),
          el('td', { class: 'n' }, String(r.played)),
          [r.won, r.drawn, r.lost, r.goalsFor, r.goalsAgainst].map((x) => el('td', { class: 'n opt' }, String(x))),
          el('td', { class: 'n' }, dg > 0 ? `+${dg}` : String(dg)),
          el('td', { class: 'n pts' }, String(r.points)), el('td', { class: 'opt' }, form(r.form)));
      })))),
    el('p', { class: 'small muted block' }, 'Calculada con los partidos confirmados del proyecto. Desempata por diferencia de goles y goles a favor, sin los demás criterios oficiales, así que puede diferir de la tabla oficial. La racha va del partido más antiguo al más reciente.'));
}

// ---------- Historial ----------

async function loadHistory() {
  const h = await api('/api/history');
  const kinds = { PREDICTABLE: 'Más predecibles', VALUE: 'Diferencia con el mercado' };
  const rows = h.entries.map(({ published: p, settled: s }) => {
    const gone = p.type === 'WITHDRAWN';
    return [fullDay(p.date), `${team(p.home).name} vs ${team(p.away).name}`, kinds[p.kind],
      gone ? 'Retirada antes del partido' : MARKETS[p.market] || p.market, p.probability === null ? '–' : pct(p.probability),
      p.odds === null ? '–' : num(p.odds), gone ? '–' : s ? `${s.won ? 'Acertada' : 'Fallada'} (${s.homeGoals}-${s.awayGoals})` : 'Pendiente'];
  });
  fill($('#history'),
    head('Historial', 'Cada sugerencia se guarda antes del partido y cuenta la última versión publicada. Las falladas también aparecen; la simulación histórica está en Rendimiento.'),
    section('Balance', table(['Tipo', '#Cerradas', '#Aciertos', '#Acierto real', '#Acierto esperado', '#Con cuota', '#ROI'],
      h.stats.map((s) => [kinds[s.kind], String(s.settled), String(s.hits), s.settled ? pct(s.hits / s.settled, 1) : '–',
        pct(s.expected, 1), String(s.withOdds), signed(s.roi)])),
    el('p', { class: 'small muted' }, 'El ROI supone 1 unidad por sugerencia a la cuota promedio y solo incluye las que tenían cuota. Con pocos casos depende mucho de la suerte.')),
    section('Sugerencias', rows.length ? table(['Fecha', 'Partido', 'Tipo', 'Sugerencia', '#Probabilidad', '#Cuota', 'Resultado'], rows)
      : el('p', { class: 'empty' }, 'Todavía no hay sugerencias guardadas. Aparecerán cuando un partido cumpla las reglas.')));
}

// ---------- Rendimiento ----------

function calibrationChart(bins) {
  const W = 480; const H = 360; const L = 62; const B = 50; const T = 16; const R = 30;
  const x = (v) => L + v * (W - L - R);
  const y = (v) => H - B - v * (H - B - T);
  const g = svg('svg', { viewBox: `0 0 ${W} ${H}`, class: 'plot', role: 'group', 'aria-label': 'Calibración del modelo' });
  for (const v of [0, 0.25, 0.5, 0.75, 1]) {
    g.append(svg('line', { x1: x(0), x2: x(1), y1: y(v), y2: y(v), class: 'grid' }),
      svg('text', { x: L - 8, y: y(v) + 4, 'text-anchor': 'end' }, pct(v)),
      svg('text', { x: x(v), y: H - B + 18, 'text-anchor': 'middle' }, pct(v)));
  }
  g.append(svg('line', { x1: x(0), y1: y(0), x2: x(1), y2: y(1), class: 'ideal' }),
    svg('text', { x: x(0.5), y: H - 10, 'text-anchor': 'middle' }, 'Probabilidad del modelo'),
    svg('text', { x: 15, y: y(0.5), 'text-anchor': 'middle', transform: `rotate(-90 15 ${y(0.5)})` }, 'Frecuencia real'));
  for (const b of bins) {
    const hit = svg('circle', { cx: x(b.predicted), cy: y(b.observed), r: 14, class: 'hit', role: 'img' });
    g.append(svg('circle', { cx: x(b.predicted), cy: y(b.observed), r: 5, class: 'dot' }),
      tip(hit, `${pct(b.observed, 1)} real`, `Modelo: ${pct(b.predicted, 1)}, en ${b.count} probabilidades`));
  }
  return g;
}

function conclusions(r) {
  const diff = (name) => r.comparisons.find((c) => c.reference === name).difference;
  const f = diff('Frecuencia histórica');
  const m = diff('Mercado (modelo sin cuotas)');
  return [
    m.low > 0 ? 'Las cuotas del mercado predijeron mejor que el modelo.' : m.high < 0 ? 'El modelo predijo mejor que las cuotas del mercado.' : 'No quedó demostrada una diferencia con el mercado.',
    f.high < 0 ? 'El modelo superó a la frecuencia histórica.' : 'Su ventaja sobre la frecuencia histórica no quedó demostrada.',
  ].join(' ');
}

async function loadPerformance() {
  const r = await api('/api/performance');
  const m = r.models[r.chosen];
  const row = (name, x, chosen) => ({ chosen, cells: [name, num(x.logLoss, 4), num(x.rps, 4), num(x.brier, 4), pct(x.accuracy, 1), num(x.macroF1, 3), num(x.ece, 3)] });
  const compare = r.comparisons.map((c) => {
    const d = c.difference;
    // Solo la última comparación usa la versión con cuotas.
    const ours = c.reference.includes('versión con cuotas') ? 'La versión con cuotas fue mejor' : 'El modelo fue mejor';
    return [c.reference, num(d.mean, 4), `${num(d.low, 4)} a ${num(d.high, 4)}`, d.high < 0 ? ours : d.low > 0 ? 'La referencia fue mejor' : 'Diferencia no demostrada'];
  });
  const outcomes = ['Local', 'Empate', 'Visitante'];
  const groups = (o, name) => Object.entries(o).map(([k, g]) => [name(k), String(g.n), num(g.logLoss, 4), pct(g.accuracy, 1)]);
  fill($('#performance'),
    head('Rendimiento', `Prueba final con ${r.n} partidos (${r.tournaments.map(tournament).join(' y ')}) que no se usaron para elegir la configuración. Se ejecutó una sola vez: ${stamp(r.runAt)}.`),
    el('p', { class: 'verdict' }, conclusions(r), ' ',
      r.valueProven ? 'El ROI simulado tuvo un intervalo positivo, pero no garantiza ganancias.'
        : `El valor frente a las cuotas no quedó demostrado: el ROI simulado fue de ${signed(r.value.roi.mean)}.`),
    el('div', { class: 'figures' },
      figure(pct(m.accuracy, 1), `Aciertos del modelo. Mercado: ${pct(r.market.accuracy, 1)}`),
      figure(num(m.logLoss, 4), `Log loss. Mercado: ${num(r.market.logLoss, 4)} (menos es mejor)`),
      figure(signed(r.value.roi.mean), `ROI simulado. IC 95%: ${signed(r.value.roi.low)} a ${signed(r.value.roi.high)}`),
      figure(String(r.value.worstStreak), `Fallos seguidos en la peor racha, de ${r.value.bets} apuestas`)),
    section('Modelos y referencias', table(['Modelo', '#Log loss', '#RPS', '#Brier', '#Acierto', '#F1', '#ECE'], [
      row('Mercado (cuotas sin margen)', r.market), row('Modelo elegido + cuotas', r.withOdds),
      ...Object.entries(r.models).sort((a, b) => a[1].logLoss - b[1].logLoss)
        .map(([k, x]) => row(`${MODELS[k] || k}${k === r.chosen ? ' (elegido)' : ''}`, x, k === r.chosen))]),
    el('p', { class: 'small muted' }, `En log loss, RPS, Brier y ECE, menos es mejor; en acierto y F1, más es mejor. Elegir siempre al local acierta ${pct(r.alwaysHomeAccuracy, 1)}.`)),
    section('Diferencia de log loss', table(['Referencia', '#Diferencia', '#IC 95%', 'Conclusión'], compare),
      el('p', { class: 'small muted' }, 'Un valor negativo favorece a nuestro modelo. Si el intervalo incluye el cero, la diferencia no está demostrada.')),
    section('Sugerencias por tipo', table(['Tipo', 'Estado', '#Validación', '#Prueba', '#Lo normal', '#Casos (prueba)'],
      Object.entries(r.rules).map(([k, x]) => [FAMILIES[k], RULES[x.status], pct(x.validation.hits / x.validation.cases, 1),
        pct(x.test.hits / x.test.cases, 1), pct(x.test.baseRate, 1), String(x.test.cases)])),
    el('p', { class: 'small muted' }, 'Superar lo normal no significa ganar dinero: depende de la cuota. El ROI simulado usa la cuota promedio de cierre y 1 unidad por apuesta 1X2.')),
    section('Calibración', el('p', { class: 'small muted' }, 'Sobre la diagonal, la probabilidad coincide con lo que ocurrió. Por debajo, el resultado ocurrió menos de lo previsto.'),
      calibrationChart(m.calibration),
      el('details', {}, el('summary', {}, 'Ver en tabla'),
        table(['#Modelo', '#Real', '#Cantidad'], m.calibration.map((b) => [pct(b.predicted, 1), pct(b.observed, 1), String(b.count)])))),
    section('Aciertos por resultado', table(['Resultado real', '#Predijo local', '#Predijo empate', '#Predijo visitante'],
      m.confusion.map((c, i) => [outcomes[i], ...c.map(String)]))),
    section('Por torneo y fase', table(['Grupo', '#Partidos', '#Log loss', '#Acierto'],
      [...groups(r.byTournament, tournament), ...groups(r.byStage, (k) => STAGES[k])])),
    section('Goles', table(['Mercado', '#Dixon-Coles', '#Ajustado al 1X2', '#Frecuencia normal'],
      Object.entries(r.goals.brierRawAdjustedBase).map(([k, v]) => [k, ...v.map((z) => num(z, 4))])),
    el('p', { class: 'small muted' }, 'Error Brier: menos es mejor.'),
    el('details', {}, el('summary', {}, `Los ${r.n} pronósticos de la prueba`),
      table(['Fecha', 'Partido', '#Local', '#Empate', '#Visitante', '#Marcador'], r.predictions.map((p) => [
        fullDay(p.date), `${team(p.home).name} vs ${team(p.away).name}`, ...p.probabilities.map((v) => pct(v)), `${p.homeGoals}-${p.awayGoals}`])))));
}

// ---------- Datos ----------

async function loadData() {
  const d = await api('/api/data');
  const q = d.quality;
  const s = d.status;
  const csv = (title, rows) => el('details', {}, el('summary', {}, `${title}: ${Math.max(0, rows.length - 1)}`),
    rows.length > 1 ? table(rows[0], rows.slice(1)) : el('p', {}, 'Ninguno.'));
  fill($('#data'),
    head('Datos', 'Origen de los partidos, estado de las fuentes y última actualización.'),
    d.running && flag('', 'Hay una actualización en curso.'),
    q && el('div', { class: 'figures' },
      figure(Object.values(q.byConfidence).reduce((a, b) => a + b, 0).toLocaleString('es-MX'), 'Partidos aceptados'),
      figure((q.byConfidence.CONFIRMED || 0).toLocaleString('es-MX'), 'Confirmados por dos o más fuentes'),
      figure((q.byConfidence.WARMUP || 0).toLocaleString('es-MX'), 'De 2010 a 2012, solo para inicializar'),
      figure(d.credits ? `${d.credits.used}/${d.creditLimit}` : '–', d.hasApiKey
        ? `Créditos de The Odds API usados (límite propio). Consulta: ${stamp(d.credits && d.credits.updatedAt)}` : 'Sin clave de The Odds API')),
    section('Fuentes',
      s ? [table(['Fuente', 'Estado', 'Detalle', 'Última descarga correcta'], Object.entries(s.sources).map(([k, v]) => [
        k, v.ok ? 'Correcta' : 'Con error', v.detail, stamp(s.lastOk[k])])),
      el('p', {}, `Última actualización completa: ${stamp(s.finishedAt)}. Control de calidad: ${s.qualityPassed ? 'aprobado' : `no aprobado. ${s.problems.join('. ')}`}.`),
      s.error && flag('Error', s.error)]
        : el('p', { class: 'empty' }, 'Todavía no se ha hecho una actualización completa.')),
    section('Modelo activo', table(['Versión', 'Tipo', 'Entrenado', 'Datos hasta', '#Partidos'], [[d.model.version,
      MODELS[d.model.chosen] || d.model.chosen, stamp(d.model.trainedAt), fullDay(d.model.dataEnd), d.model.matches.toLocaleString('es-MX')]]),
    s && el('p', { class: 'small muted' }, `Reentrenamiento: ${s.retrain}.`)),
    q && section('Calidad',
      el('p', {}, `Se aceptaron ${q.acceptedA} de ${q.totalA} partidos de football-data. Con una sola fuente desde 2012: ${q.byConfidence.SINGLE_SOURCE || 0}.`),
      el('details', {}, el('summary', {}, 'Cobertura por torneo'),
        table(['Torneo', '#Aceptados', '#En football-data'], Object.entries(q.byTournament).reverse()
          .map(([k, v]) => [tournament(k), String(v.accepted), String(v.inA)]))),
      csv('Partidos rechazados', d.rejected), csv('Conflictos resueltos por mayoría', d.conflicts)));
}

// ---------- Simulador ----------

function formFields() {
  const f = $('#form');
  const two = ['QUARTERFINAL', 'SEMIFINAL', 'FINAL'].includes(f.stage.value);
  const visible = { regular: f.stage.value === 'REGULAR', legs: two, second: two && f.leg.value === '2' };
  for (const n of f.querySelectorAll('[data-for]')) n.hidden = !visible[n.dataset.for];
}

async function loadManual() {
  const f = $('#form');
  if (f.home.options.length) return;
  for (const s of [f.home, f.away]) s.append(...teamList.map((t) => el('option', { value: t.id }, t.name)));
  f.home.value = 'america';
  f.away.value = 'guadalajara';
  f.date.value = new Intl.DateTimeFormat('en-CA', { timeZone: ZONE }).format(new Date(Date.now() + 86400000));
  formFields();
}

async function submitManual(e) {
  e.preventDefault();
  const f = e.target;
  const body = {};
  for (const input of f.elements) {
    const hidden = input.closest('[data-for]');
    if (!input.name || input.value === '' || (hidden && hidden.hidden)) continue;
    body[input.name] = input.type === 'number' ? Number(input.value) : input.value;
  }
  if (body.leg) body.leg = Number(body.leg);
  const out = $('#manual-result');
  const button = f.querySelector('button');
  button.disabled = true;
  try {
    const r = await api('/api/predict', body);
    fill(out,
      section(`${team(r.home).name} vs ${team(r.away).name}`, outcome(r.shown, r.home, r.away),
        el('p', { class: 'small muted' }, `Goles esperados: ${num(r.expectedHome, 1)} - ${num(r.expectedAway, 1)}. ${basis(r)}`),
        r.suggestion && suggestion(r.suggestion, 'Cumple las reglas de sugerencia'),
        valueEntry({ prediction: r }),
        r.blockers.length > 0 && flag('Sin sugerencia', `${r.blockers.join('. ')}.`),
        warnings(r)),
      section('Comparativa', tape(r)), analysis(r));
  } catch (err) {
    fill(out, flag('No se pudo calcular', err.message));
  } finally {
    button.disabled = false;
  }
}

// ---------- Navegación ----------

const LOADERS = {
  today: loadToday, match: loadMatch, table: loadTable, manual: loadManual, history: loadHistory,
  performance: loadPerformance, data: loadData,
};
const route = () => {
  const [page, arg = ''] = location.hash.slice(1).split('/');
  return Object.hasOwn(LOADERS, page) ? [page, arg] : ['today', ''];
};

async function load() {
  const at = location.hash;
  const [page, arg] = route();
  try {
    await loadTeams();
    if (!today) await fetchToday().catch(() => {}); // La tira no debe impedir ver las demás secciones.
    await LOADERS[page](arg);
    if (at === location.hash && !$('#message').dataset.keep) $('#message').hidden = true;
  } catch (err) {
    if (at === location.hash) message(err.message);
  }
}

async function navigate() {
  const [page] = route();
  $('#tip').hidden = true;
  delete $('#message').dataset.keep;
  for (const s of document.querySelectorAll('main > section')) s.hidden = s.id !== page;
  for (const a of document.querySelectorAll('nav a')) {
    if (a.hash === `#${page}` || (page === 'match' && a.hash === '#today')) a.setAttribute('aria-current', 'page');
    else a.removeAttribute('aria-current');
  }
  scrollTo(0, 0);
  await load();
}

/** Actualización periódica: no interrumpe si hay un detalle abierto o un elemento enfocado en la sección. */
async function autoRefresh() {
  const [page] = route();
  const s = document.getElementById(page);
  if (document.hidden || !['today', 'match', 'data'].includes(page)) return;
  if (s.querySelector('details[open]') || s.contains(document.activeElement)) return;
  await load();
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
  b.textContent = 'Actualizando';
  try {
    const r = await api('/api/update', {});
    message(`${r.message}. Puede tardar unos minutos.`, true);
    for (;;) {
      await new Promise((ok) => { setTimeout(ok, 3000); });
      if (!(await api('/api/status')).running) break;
    }
    await fetchToday();
    await load();
    message('Actualización terminada. El resultado está en Datos.', true);
  } catch (err) {
    message(err.message, true);
  } finally {
    b.disabled = false;
    b.textContent = 'Actualizar';
  }
}

function themeLabel() {
  $('#theme').textContent = document.documentElement.dataset.theme === 'dark' ? 'Modo claro' : 'Modo oscuro';
}
$('#theme').addEventListener('click', () => {
  const root = document.documentElement;
  if (root.dataset.theme === 'dark') delete root.dataset.theme;
  else root.dataset.theme = 'dark';
  try {
    localStorage.setItem('theme', root.dataset.theme || 'light');
  } catch (e) {
    // El cambio se aplica aunque no se pueda guardar.
  }
  themeLabel();
});
$('#refresh').addEventListener('click', update);
$('#form').addEventListener('submit', submitManual);
$('#form').addEventListener('change', formFields);
addEventListener('hashchange', navigate);
setInterval(autoRefresh, 60000);
themeLabel();
navigate();
