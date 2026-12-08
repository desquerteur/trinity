'use strict';

// Fixed examples only. This file never opens a connection or starts a timer.
// The layout arithmetic below is the executable form of the timer section in style.md; the Compose
// proposal (compose-proposal.patch) ports the same numbers. preview.test.cjs keeps all three in step.
const concepts = {
  poster: { number: '01', name: 'Poster', home: 'Portrait face', detail: 'The countdown above the untouched face.' },
  orbit: { number: '02', name: 'Orbit', home: 'Clock standby', detail: 'A remaining-time dial beside the clock.' },
  split: { number: '03', name: 'Split', home: 'Landscape face', detail: 'The face beside a ledger of everything running.' },
};

// Numeric tokens in dp (sizes) and sp (type). Names and values are listed in style.md.
const tokens = {
  phone: {
    inset: 16, valueMax: 144, valueMin: 72, alert: 72, alertMin: 32, caption: 14, label: 20, row: 24,
    rowHeight: 36, meta: 14, button: 20, stopHeight: 64, measure: 320, progress: 6, stroke: 8, clock: 56,
  },
  tablet: {
    inset: 32, valueMax: 208, valueMin: 120, alert: 112, alertMin: 48, caption: 20, label: 28, row: 36,
    rowHeight: 52, meta: 20, button: 28, stopHeight: 80, measure: 480, progress: 8, stroke: 12, clock: 96,
  },
};
const metrics = {
  gap: 4, group: 12, column: 12, reserve: 32, captionReserve: 96, lineText: 1.3, lineAlert: 1.1, clockIdle: 88, mic: 8, micBottom: 14,
  haloOffset: 4, haloWidth: 2, digitEm: 0.58, colonEm: 0.27, letterEm: 0.56, digitHeight: 0.711, dpMm: 0.15875,
  glow: 0.22, dialChord: 0.8, dialValue: 0.34, dialShare: 0.72, dialLabel: 0.62, ledger: 1.5, alertSplit: 0.5,
  fontScaleMax: 1.3, driftX: 12, driftY: 9, // Compose only
};
// Reference frames in dp, short side first: Galaxy A51 / A05s class phone and the SM-T720 tablet.
const frames = { phone: [411, 914], tablet: [711, 1138] };
// Share of the screen the eyes (or the standby clock) keep while a countdown or alert is shown: left, top, right, bottom.
const eyeFrames = {
  poster: { portrait: [0, 0, 1, 1], landscape: [0, 0.46, 1, 1] },
  split: { portrait: [0, 0, 1, 0.46], landscape: [0, 0, 0.44, 1] },
  orbit: { portrait: [0, 0, 1, 0.4], landscape: [0, 0, 0.44, 1] },
};
const maxRows = {
  poster: { portrait: 2, landscape: 0 }, split: { portrait: 3, landscape: 3 }, orbit: { portrait: 2, landscape: 4 },
};

const pasta = { id: 'pasta', kind: 'timer', label: 'Pasta', remaining: 222000, duration: 600000 };
const tea = { id: 'tea', kind: 'timer', label: 'Tea', remaining: 485000, duration: 540000 };
const eggs = { id: 'eggs', kind: 'timer', label: 'Eggs', remaining: 94000, duration: 420000, paused: true };
const bins = { id: 'bins', kind: 'reminder', label: 'Put the bins out', when: 'Tue 19:30', clock: '19:30' };
const alarm = { id: 'wake', kind: 'alarm', label: 'Wake up', when: 'Wed 07:00', clock: '07:00' };
const longTimer = { id: 'long', kind: 'timer', label: 'Check the backup once the full archive has finished transferring', remaining: 443696000, duration: 500000000 };
const mixed = [pasta, tea, bins, alarm];
const fixtures = {
  multi: { items: mixed },
  running: { items: [pasta] },
  paused: { items: [{ ...pasta, paused: true }, bins] },
  busy: { items: [pasta, tea, eggs, bins, alarm] },
  ring: { items: [tea, bins, alarm], ring: pasta },
  'reminder-ring': { items: [tea, alarm], ring: bins },
  'alarm-ring': { items: [bins], ring: alarm },
  scheduled: { items: [bins, alarm] },
  clock: { items: mixed, standby: 'clock' },
  black: { items: mixed, standby: 'black' },
  stress: { items: [longTimer, bins, alarm] },
  empty: { items: [] },
};
const kinds = { timer: 'Timer', reminder: 'Reminder', alarm: 'Alarm' };
const alerts = { timer: 'Time’s up', reminder: 'Reminder', alarm: 'Alarm' };
const options = {
  concept: ['all', ...Object.keys(concepts), 'auto'], state: Object.keys(fixtures),
  display: ['day', 'night'], orientation: ['portrait', 'landscape'], device: ['phone', 'tablet'],
  surface: ['both', 'face', 'web'],
};

function parseParams(search) {
  const values = new URLSearchParams(search);
  return Object.fromEntries([...Object.entries(options).map(([key, vals]) => {
    const value = values.get(key);
    return [key, vals.includes(value) ? value : vals[0]];
  }), ['shot', values.get('shot') === '1']]);
}

function formatLeft(ms) {
  const seconds = Number.isFinite(ms) ? Math.max(0, Math.ceil(ms / 1000)) : 0;
  const pad = x => String(x).padStart(2, '0');
  const hours = Math.floor(seconds / 3600);
  return (hours ? hours + ':' : '') + pad(Math.floor(seconds / 60) % 60) + ':' + pad(seconds % 60);
}

function fractionLeft(item) {
  return item?.duration > 0 && Number.isFinite(item.remaining)
    ? Math.max(0, Math.min(1, item.remaining / item.duration)) : 0;
}
function valueOf(item) { return item.kind === 'timer' ? formatLeft(item.remaining) : item.clock; }
function escape(s) { return String(s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'})[c]); }

// Fixtures use the dashboard's due-time order. A running countdown leads; a paused one leads only
// when nothing else is counting down; scheduled items never take the hero position on the face.
function groups(items) {
  const timers = items.filter(t => t.kind === 'timer');
  const running = [...timers.filter(t => !t.paused), ...timers.filter(t => t.paused)];
  const scheduled = items.filter(t => t.kind !== 'timer');
  const primary = running[0] ?? scheduled[0];
  return { primary, others: items.filter(t => t !== primary), running, scheduled };
}
function queueOrder(items) {
  const { running, scheduled } = groups(items);
  return [...running, ...scheduled];
}

// The view Trinity picks on its own. Ringing always wakes the display, so it uses the awake views.
function autoView(orientation, standby) {
  return standby === 'clock' ? 'orbit' : orientation === 'landscape' ? 'split' : 'poster';
}

// --- layout arithmetic (dp) -------------------------------------------------------------------

/** Mirrors FaceLayout.set() in ui/FaceController.kt for the soft eye shape. */
function eyeLayout(width, height) {
  const landscape = width > height;
  const base = Math.max(1, landscape ? Math.min(width * 0.22, height * 0.42) : Math.min(width * 0.3, height * 0.2));
  return { width: base, height: base * 1.28, gap: base * (landscape ? 0.62 : 0.48) };
}
/** Advance width of a hero text in em: tabular digits, colons, anything else as an average letter. */
function valueEm(text) {
  let em = 0;
  for (const c of String(text)) em += /\d/.test(c) ? metrics.digitEm : c === ':' ? metrics.colonEm : metrics.letterEm;
  return em;
}
function fitValue(text, width, height, max) {
  return Math.max(1, Math.floor(Math.min(max, width / valueEm(text), height)));
}
function clamp(n, low, high) { return Math.max(low, Math.min(high, n)); }

function sceneOf(fixture) {
  const { primary, others } = groups(fixture.items);
  const ring = fixture.ring;
  const standby = ring ? '' : fixture.standby ?? '';
  const lead = ring ?? (primary?.kind === 'timer' ? primary : undefined);
  const rest = queueOrder(ring || !lead ? fixture.items : others);
  // A ringing timer says so, a ringing alarm shows its time, a ringing reminder shows what to remember.
  const text = ring ? (ring.kind === 'timer' ? alerts.timer : ring.kind === 'alarm' ? ring.clock : ring.label)
    : lead ? formatLeft(lead.remaining) : '';
  return {
    ring, lead, rest, standby, text, hero: ring ? 'alert' : lead ? 'value' : 'none',
    timeLike: /^[\d:]+$/.test(text), paused: !ring && !!lead?.paused,
  };
}

/**
 * Where everything sits for one view on one frame. All rectangles are in dp from the top left of
 * the safe area. `size` overrides the reference frame (short side first) for other screens.
 */
function plan(view, device, orientation, scene, size) {
  const t = tokens[device], m = metrics;
  const [short, long] = size ?? frames[device];
  const portrait = orientation === 'portrait';
  const W = portrait ? short : long, H = portrait ? long : short;
  const i = t.inset, line = n => n * m.lineText;
  const out = { view, W, H, rows: 0, hidden: 0, fs: 0 };
  if (scene.standby === 'black') return out;
  let f = scene.hero === 'none' ? [0, 0, 1, 1] : eyeFrames[view][orientation];
  // Poster in landscape has no room below the eyes: while ringing they share their band with Stop.
  if (view === 'poster' && !portrait && scene.hero === 'alert') f = [f[0], f[1], m.alertSplit, f[3]];
  const face = { x: f[0] * W, y: f[1] * H, w: (f[2] - f[0]) * W, h: (f[3] - f[1]) * H };
  const eye = eyeLayout(face.w, face.h), glow = eye.width * m.glow;
  const eyes = {
    x: face.x + face.w / 2 - eye.width - eye.gap / 2 - glow, y: face.y + face.h / 2 - eye.height / 2 - glow,
    w: 2 * eye.width + eye.gap + 2 * glow, h: eye.height + 2 * glow, eye, glow,
  };
  out.face = face;
  if (scene.standby === 'clock') out.clock = face; else out.eyes = eyes;
  const others = scene.rest.length;
  if (scene.hero === 'none') {
    out.hidden = Math.max(0, others - 1);
    if (others) out.quiet = { x: i, y: i, w: W - 2 * i, h: line(t.label) };
    return out;
  }

  const ringing = scene.hero === 'alert';
  let board, stop;
  if (view === 'poster') {
    board = { x: i, y: i, w: W - 2 * i, h: (portrait ? eyes.y : face.y) - i };
    if (ringing) {
      const free = portrait ? W - 2 * i : W - face.w - m.column - i;
      const w = Math.min(t.measure, free);
      stop = portrait ? { x: (W - w) / 2, y: H - m.reserve - i - t.stopHeight, w, h: t.stopHeight }
        : { x: face.w + m.column + (free - w) / 2, y: face.y + (face.h - t.stopHeight) / 2, w, h: t.stopHeight };
    }
  } else {
    board = portrait ? { x: i, y: face.h, w: W - 2 * i, h: H - face.h - m.reserve }
      : { x: face.w + m.column, y: i, w: W - face.w - m.column - i, h: H - i - m.reserve };
    if (ringing) {
      const w = Math.min(board.w, t.measure * (view === 'split' ? m.ledger : 1));
      stop = { x: view === 'split' ? board.x : board.x + (board.w - w) / 2, y: board.y + board.h - t.stopHeight, w, h: t.stopHeight };
    }
  }
  const inside = stop && view !== 'poster' ? m.group + t.stopHeight : 0;
  const metaLine = m.gap + line(t.meta);
  const waiting = ringing && others ? metaLine : 0;
  let lines = 1;

  if (view === 'orbit') {
    const d = Math.floor(Math.min(board.w, board.h - inside - waiting, portrait ? board.h * m.dialShare : Infinity));
    out.dial = { d, x: board.x + (board.w - d) / 2, y: portrait || ringing ? board.y : board.y + (board.h - d) / 2 };
    if (scene.timeLike) {
      out.fs = fitValue(scene.text, d * m.dialChord, d * m.dialValue, t.valueMax);
    } else {
      const em = valueEm(scene.text), chord = d * m.dialChord;
      lines = em * t.alert <= chord ? 1 : 2;
      out.fs = Math.floor(clamp(Math.min(t.alert, (chord * lines) / em, (d * m.dialValue) / (m.lineAlert * lines)), t.alertMin, t.alert));
    }
    if (!ringing && portrait) out.rows = clamp(Math.floor((board.h - d - m.group) / t.rowHeight), 0, Math.min(others, maxRows.orbit.portrait));
    if (!ringing && !portrait && scene.standby === 'clock') {
      out.clockRows = clamp(Math.floor((face.h - 2 * i - line(t.clock) - m.group) / t.rowHeight), 0, Math.min(others, maxRows.orbit.landscape));
    }
    out.hidden = others - out.rows - (out.clockRows ?? 0);
    if (out.rows && out.hidden && board.h - d - m.group - out.rows * t.rowHeight < metaLine) { out.rows--; out.hidden++; }
  } else {
    // A paused countdown trades emphasis: the caption grows to label size and takes the ink, the digits go quiet.
    const head = line(scene.paused ? t.label : t.caption) + m.gap + (ringing ? 0 : 2 * m.gap + t.progress) + m.gap + line(t.label);
    const room = board.h - head - inside - waiting;
    let heroHeight;
    if (scene.timeLike) {
      const lineHeight = ringing ? m.lineAlert : 1;
      out.fs = fitValue(scene.text, board.w, room / lineHeight, t.valueMax);
      heroHeight = out.fs * lineHeight;
    } else {
      // Words: the alert size when it fits on one line, otherwise two lines, never below alertMin.
      const em = valueEm(scene.text);
      lines = em * t.alert <= board.w ? 1 : 2;
      out.fs = Math.floor(clamp(Math.min(t.alert, (board.w * lines) / em, room / (m.lineAlert * lines)), t.alertMin, t.alert));
      heroHeight = out.fs * m.lineAlert * lines;
    }
    const left = board.h - head - heroHeight - inside - waiting;
    if (!ringing) out.rows = clamp(Math.floor((left - m.group) / t.rowHeight), 0, Math.min(others, maxRows[view][orientation]));
    out.hidden = others - out.rows;
    if (out.rows && out.hidden && left - m.group - out.rows * t.rowHeight < metaLine) { out.rows--; out.hidden++; }
  }
  out.board = board; out.stop = stop; out.lines = lines; out.ringing = ringing;
  return out;
}

/** Height of the hero digits in millimetres and their visual angle in arc minutes at a distance in metres. */
function legibility(fs, metres) {
  const mm = fs * metrics.digitHeight * metrics.dpMm;
  return { mm, arcmin: Math.atan(mm / (metres * 1000)) * (180 / Math.PI) * 60 };
}

// --- markup -----------------------------------------------------------------------------------

function num(n) { return String(Math.round(n * 10) / 10); }
function kebab(name) { return name.replace(/[A-Z]/g, c => '-' + c.toLowerCase()); }
function vars(values) {
  return Object.entries(values).map(([key, v]) => '--' + kebab(key) + ':' + (typeof v === 'number' ? num(v) : v)).join(';');
}
function rect(r) { return vars({ x: r.x, y: r.y, bw: r.w, bh: r.h }); }
const pauseGlyph = '<i class="pause" aria-hidden="true"></i>';
function valueMarkup(value, cls, isAlert = false) {
  return '<span class="' + cls + (isAlert ? ' alert' : value.length > 5 ? ' long' : '') + '">' + escape(value) + '</span>';
}
function more(count) { return count > 0 ? '<span class="meta">+' + count + ' more</span>' : ''; }
function rowsMarkup(items, count) {
  if (!count) return '';
  return '<ul class="rows">' + items.slice(0, count).map(t => '<li' + (t.paused ? ' class="paused"' : t.kind === 'timer' ? '' : ' class="scheduled"') + '><span>'
    + escape(t.label || kinds[t.kind]) + '</span><b>' + (t.paused ? pauseGlyph : '')
    + escape(t.kind === 'timer' ? formatLeft(t.remaining) : t.when) + '</b></li>').join('') + '</ul>';
}
function stopButton(style) {
  return '<button class="stop" type="button" data-action="stop"' + (style ? ' style="' + style + '"' : '') + '>Stop</button>';
}

function renderFace(view, selection, fixture) {
  const device = selection.device ?? 'phone', orientation = selection.orientation ?? 'portrait';
  const scene = sceneOf(fixture);
  const p = plan(view, device, orientation, scene);
  const { ring, lead, rest } = scene;
  const classes = ['face', view, selection.display ?? 'day', 'face-' + orientation, device,
    scene.standby && 'sleep-' + scene.standby, ring && 'ringing', scene.paused && 'paused'].filter(Boolean).join(' ');
  const style = vars({ w: p.W, h: p.H, ...tokens[device], ...metrics });
  let content = '';
  const quiet = () => {
    const first = rest[0];
    return '<span class="quiet-text">' + kinds[first.kind] + ' · ' + escape(first.when) + ' · ' + escape(first.label) + '</span>' + more(p.hidden);
  };
  if (p.eyes) {
    content += '<div class="eyes" aria-hidden="true" style="' + vars({ x: p.eyes.x, y: p.eyes.y, ew: p.eyes.eye.width,
      eh: p.eyes.eye.height, eg: p.eyes.eye.gap, eglow: p.eyes.glow }) + '"><i class="eye"></i><i class="eye"></i></div>';
  }
  if (p.clock) {
    content += '<div class="clock-column" style="' + rect(p.clock) + '"><div class="standby-clock' + (scene.hero === 'none' ? ' idle' : '')
      + '"><span class="sr-only">Clock </span>22:41</div>' + rowsMarkup(rest, p.clockRows ?? 0)
      + (scene.hero === 'none' && rest.length ? '<p class="quiet">' + quiet() + '</p>' : '') + '</div>';
  } else if (p.quiet) {
    content += '<p class="quiet" style="' + rect(p.quiet) + '">' + quiet() + '</p>';
  }
  if (p.board) {
    const caption = '<span class="kind">' + (ring ? kinds[ring.kind] : scene.paused ? pauseGlyph + 'Paused' : kinds[lead.kind]) + '</span>';
    const value = valueMarkup(scene.text, 'value', !!ring);
    const shown = ring ?? lead;
    const labelText = ring?.kind === 'reminder' ? ring.clock : shown.label || kinds[shown.kind];
    const suffix = !ring && !p.rows && p.hidden ? ' · +' + p.hidden : '';
    const label = '<span class="label">' + escape(labelText) + suffix + '</span>';
    const left = '--left:' + (fractionLeft(lead) * 100).toFixed(1) + '%';
    const bar = ring ? '' : '<span class="bar" style="' + left + '" aria-hidden="true"></span>';
    const tail = ring ? more(rest.length) : rowsMarkup(rest, p.rows) + (p.rows ? more(p.hidden) : '');
    const body = p.dial
      ? '<div class="dial" style="' + vars({ d: p.dial.d }) + (ring ? '' : ';' + left) + '">' + caption + value + label + '</div>' + tail
      : caption + value + bar + label + tail;
    content += '<div class="board' + (p.lines > 1 ? ' two-line' : '') + '" style="' + rect(p.board) + ';' + vars({ fs: p.fs }) + '">' + body + '</div>';
    if (p.stop) content += stopButton(rect(p.stop));
  }
  return '<section class="' + classes + '" aria-label="Luna face" style="' + style + '">' + content
    + '<span class="mic" aria-hidden="true"></span></section>';
}

// One dashboard card for every view: the web dashboard does not know how a phone is held.
function renderRows(items, lead) {
  return '<ul class="web-rows">' + items.map((t, index) => {
    const timer = t.kind === 'timer';
    const state = timer ? (t.paused ? 'Paused · ' : '') + formatLeft(t.remaining) + ' left' : kinds[t.kind] + ' · ' + escape(t.when);
    return '<li class="web-row' + (t.paused ? ' paused' : lead && !index ? ' lead' : '') + '"><div><strong>' + escape(t.label) + '</strong><small>'
      + (t.paused ? pauseGlyph : '') + state + '</small>'
      + (timer ? '<span class="bar" style="--left:' + (fractionLeft(t) * 100).toFixed(1) + '%" aria-hidden="true"></span>' : '')
      + '</div><button type="button" data-action="cancel" data-id="' + escape(t.id)
      + '" aria-label="Cancel ' + escape(t.label) + '">Cancel</button></li>';
  }).join('') + '</ul>';
}
function renderWeb(concept, selection, fixture) {
  const { running, scheduled } = groups(fixture.items);
  const ring = fixture.ring;
  const top = ring ? '<div class="web-alert"><div><span class="kind">' + kinds[ring.kind] + '</span><p><strong>'
      + escape(ring.label) + '</strong> · ' + (ring.kind === 'timer' ? alerts.timer : escape(ring.clock)) + '</p></div>' + stopButton() + '</div>' : '';
  let body = '';
  if (running.length) body += '<div class="web-group"><h4>Running</h4>' + renderRows(running, true) + '</div>';
  if (scheduled.length) body += '<div class="web-group"><h4>Scheduled</h4>' + renderRows(scheduled) + '</div>';
  if (!body) body = '<p class="meta">Nothing set. Ask Luna for a timer, alarm or reminder.</p>';
  return '<section class="web-card ' + (selection.display ?? 'day') + '" aria-label="Dashboard timer card"><header>'
    + '<h3>Timers, alarms &amp; reminders</h3><p class="meta">Dashboard · showing Study phone</p></header>'
    + top + body + '<div class="web-form"><label for="request-' + concept + '">New timer, alarm or reminder (preview)</label>'
    + '<div class="input-row"><input id="request-' + concept + '" value="10 minutes for pasta" disabled>'
    + '<button type="button" disabled>Set</button></div></div></section>';
}

/** One line of measured facts under each frame: what the numbers in style.md come to on this screen. */
function facts(view, selection, fixture) {
  const scene = sceneOf(fixture);
  const p = plan(view, selection.device ?? 'phone', selection.orientation ?? 'portrait', scene);
  if (!p.fs || !scene.timeLike) return '';
  const near = legibility(p.fs, 3);
  return 'Value ' + p.fs + ' sp · digits ' + near.mm.toFixed(1) + ' mm · ' + near.arcmin.toFixed(1) + '′ at 3 m';
}

function renderConcept(concept, selection, fixture) {
  const standby = fixture.ring ? '' : fixture.standby ?? '';
  const pick = autoView(selection.orientation ?? 'portrait', standby);
  const view = concept === 'auto' ? pick : concept;
  const c = concepts[view];
  const measured = selection.surface !== 'web' ? facts(view, selection, fixture) : '';
  return '<article class="concept" data-concept="' + concept + '"><header class="concept-head">'
    + '<p class="eyebrow">View ' + c.number + ' · ' + c.home + (view === pick ? ' · used here' : '') + '</p><h2>' + c.name + '</h2><p>' + c.detail + '</p>'
    + (measured ? '<p class="facts">' + measured + '</p>' : '') + '</header>'
    + (selection.surface !== 'web' ? renderFace(view, selection, fixture) : '')
    + (selection.surface !== 'face' ? renderWeb(concept, selection, fixture) : '') + '</article>';
}

// The comparison uses a shared in-memory scenario: Stop/Cancel illustrate the visual successor only.
function interact(fixture, action, id) {
  if (action === 'stop' && fixture.ring) return { ...fixture, ring: undefined };
  if (action === 'cancel' && fixture.items.some(t => t.id === id)) {
    return { ...fixture, items: fixture.items.filter(t => t.id !== id) };
  }
  return fixture;
}

function boot(doc, win) {
  const sheet = doc.querySelector('#sheet');
  const form = doc.querySelector('#controls');
  let selection = parseParams(win.location.search);
  let fixture = fixtures[selection.state];
  const draw = () => {
    sheet.dataset.orientation = selection.orientation;
    sheet.dataset.device = selection.device;
    if (selection.concept === 'all' && selection.surface === 'both') {
      // The dashboard card is the same for every view, so the comparison shows it once.
      sheet.innerHTML = Object.keys(concepts).map(name => renderConcept(name, { ...selection, surface: 'face' }, fixture)).join('')
        + '<article class="concept shared" data-concept="shared">' + renderWeb('shared', selection, fixture) + '</article>';
    } else {
      const names = selection.concept === 'all' ? Object.keys(concepts) : [selection.concept];
      sheet.innerHTML = names.map(name => renderConcept(name, selection, fixture)).join('');
    }
  };
  doc.body.classList.toggle('shot', selection.shot);
  for (const key of Object.keys(options)) form.elements[key].value = selection[key];
  form.addEventListener('change', () => {
    const params = new URLSearchParams(new FormData(form));
    selection = { ...parseParams(params), shot: selection.shot };
    if (selection.shot) params.set('shot', '1');
    win.history.replaceState(null, '', '?' + params);
    fixture = fixtures[selection.state];
    draw();
  });
  form.addEventListener('submit', event => event.preventDefault());
  form.querySelector('#reset').addEventListener('click', () => { fixture = fixtures[selection.state]; draw(); });
  sheet.addEventListener('click', event => {
    const control = event.target.closest('button[data-action]');
    if (!control) return;
    const { action, id } = control.dataset;
    const scope = control.closest('.concept').dataset.concept;
    const next = interact(fixture, action, id);
    if (next === fixture) return;
    fixture = next;
    draw();
    doc.querySelector('#announcement').textContent = action === 'stop' ? 'Preview alert stopped.' : 'Preview item cancelled.';
    if (!selection.shot) {
      // The control disappeared; move to an available control instead of losing keyboard focus.
      (sheet.querySelector('[data-concept="' + scope + '"] button[data-action]') || form.querySelector('#reset')).focus();
    }
  });
  draw();
}
if (typeof document !== 'undefined') boot(document, window);
if (typeof module !== 'undefined') module.exports = {
  concepts, fixtures, tokens, metrics, frames, eyeFrames, maxRows, parseParams, formatLeft, fractionLeft, groups,
  queueOrder, autoView, eyeLayout, valueEm, fitValue, sceneOf, plan, legibility, renderConcept, interact,
};
