'use strict';

// Fixed examples only. This file never opens a connection or starts a timer.
const concepts = {
  poster: { number: '01', name: 'Poster', detail: 'A single, oversized countdown above the eyes.' },
  orbit: { number: '02', name: 'Orbit', detail: 'A remaining-time dial below a smaller face.' },
  split: { number: '03', name: 'Split', detail: 'A face and a ledger, with the next item in view.' },
};
const pasta = { id: 'pasta', kind: 'timer', label: 'Pasta', remaining: 222000, duration: 600000 };
const tea = { id: 'tea', kind: 'timer', label: 'Tea', remaining: 485000, duration: 540000 };
const bins = { id: 'bins', kind: 'reminder', label: 'Put the bins out', when: 'Tue 19:30', clock: '19:30' };
const alarm = { id: 'wake', kind: 'alarm', label: 'Wake up', when: 'Wed 07:00', clock: '07:00' };
const longTimer = { id: 'long', kind: 'timer', label: 'Check the backup once the full archive has finished transferring', remaining: 443696000, duration: 500000000 };
const mixed = [pasta, tea, bins, alarm];
const fixtures = {
  multi: { items: mixed },
  running: { items: [pasta] },
  ring: { items: [tea, bins, alarm], ring: pasta },
  'reminder-ring': { items: [tea, alarm], ring: bins },
  scheduled: { items: [bins, alarm] },
  clock: { items: mixed, standby: 'clock' },
  black: { items: mixed, standby: 'black' },
  stress: { items: [longTimer, bins, alarm] },
  empty: { items: [] },
};
const kinds = { timer: 'Timer', reminder: 'Reminder', alarm: 'Alarm' };
const alerts = { timer: 'Time’s up', reminder: 'Reminder', alarm: 'Alarm' };
const options = {
  concept: ['all', ...Object.keys(concepts)], state: Object.keys(fixtures),
  display: ['day', 'night'], orientation: ['portrait', 'landscape'], surface: ['both', 'face', 'web'],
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

// Fixtures use the dashboard's due-time order; the face elevates the first countdown.
function groups(items) {
  const running = items.filter(t => t.kind === 'timer');
  const scheduled = items.filter(t => t.kind !== 'timer');
  const primary = running[0] ?? scheduled[0];
  return { primary, others: items.filter(t => t !== primary), running, scheduled };
}
function valueMarkup(value, cls, isAlert = false) {
  return '<span class="' + cls + (isAlert ? ' alert' : value.length > 5 ? ' long' : '') + '">' + escape(value) + '</span>';
}
function meta(items) {
  return items.length ? '<span class="meta">+' + items.length + ' more</span>' : '';
}
function stopButton() { return '<button class="stop" type="button" data-action="stop">Stop</button>'; }

function renderFace(concept, selection, fixture) {
  const { primary, others } = groups(fixture.items);
  const ring = fixture.ring;
  const eyes = '<div class="eyes" aria-hidden="true"><i class="eye"></i><i class="eye"></i></div>';
  const mic = '<span class="mic" aria-hidden="true"></span>';
  const standby = ring ? '' : fixture.standby ?? '';
  const classes = ['face', concept, selection.display, 'face-' + selection.orientation,
    standby, ring ? 'ringing mixed' : primary ? 'mixed' : ''].join(' ');
  let content = eyes;
  if (standby === 'black') content = '';
  else if (standby === 'clock') {
    content = (primary ? '<div class="primary"><span class="kind">' + kinds[primary.kind] + ' · ' + escape(primary.label)
      + '</span>' + valueMarkup(valueOf(primary), 'value') + '</div>' : '')
      + '<div class="standby-clock"><span class="sr-only">Clock </span>22:41</div>';
  } else if (ring || primary) {
    const visible = ring ?? primary;
    const value = valueMarkup(ring ? alerts[ring.kind] : valueOf(primary), 'value', !!ring);
    const kind = '<span class="kind">' + (ring ? 'Ringing' : kinds[primary.kind]) + '</span>';
    let lead = kind + value;
    if (concept === 'orbit' && (ring || primary.kind === 'timer')) {
      lead = '<div class="dial" style="--left:' + (fractionLeft(primary) * 100).toFixed(1) + '%">' + lead + '</div>';
    }
    const label = escape(visible.label) + (visible.kind !== 'timer' && !ring ? ' · ' + escape(visible.when.split(' ')[0]) : '');
    const next = others[0];
    const secondary = ring ? meta(fixture.items) : concept === 'split' && next
      ? '<div class="next-line"><span>Next · ' + escape(next.label) + ' · ' + escape(next.when || valueOf(next))
        + '</span>' + meta(others.slice(1)) + '</div>' : meta(others);
    content = '<div class="primary">' + lead + '<span class="label">' + label + '</span>' + secondary + '</div>'
      + eyes + (ring ? stopButton() : '');
  }
  return '<section class="' + classes + '" aria-label="Luna face"><div class="face-inner">' + content + '</div>' + mic + '</section>';
}

function renderRows(items) {
  if (!items.length) return '<p class="meta">Nothing here yet.</p>';
  return '<ul class="web-rows">' + items.map(t => '<li class="web-row"><div><strong>' + escape(t.label)
    + '</strong><small>' + kinds[t.kind] + ' · ' + escape(t.when || valueOf(t))
    + '</small></div><button type="button" data-action="cancel" data-id="' + escape(t.id)
    + '" aria-label="Cancel ' + escape(t.label) + '">Cancel</button></li>').join('') + '</ul>';
}
function renderWeb(concept, selection, fixture) {
  const { primary, others, running, scheduled } = groups(fixture.items);
  const top = fixture.ring ? '<div class="web-alert"><div><span class="kind">Ringing</span><p><strong>'
      + escape(fixture.ring.label) + '</strong> · ' + alerts[fixture.ring.kind] + '</p></div>' + stopButton() + '</div>' : '';
  let body = '';
  if (concept === 'split') {
    body = '<div class="web-group"><h4>Running</h4>' + renderRows(running) + '</div>'
      + '<div class="web-group"><h4>Scheduled</h4>' + renderRows(scheduled) + '</div>';
  } else if (primary) {
    const value = valueMarkup(primary.when || valueOf(primary), 'web-value');
    const dial = concept === 'orbit' && primary.kind === 'timer';
    body = '<div class="web-hero">' + (dial ? '<div class="web-dial" style="--left:' + (fractionLeft(primary) * 100).toFixed(1) + '%">' + value + '</div>' : '')
      + '<div><span class="kind">' + (primary.kind === 'timer' ? 'Leading countdown' : 'Next scheduled')
      + '</span>' + (!dial ? value : '') + '<strong>' + escape(primary.label)
      + '</strong></div><div class="hero-action"><button type="button" data-action="cancel" data-id="' + escape(primary.id)
      + '" aria-label="Cancel ' + escape(primary.label) + '">Cancel</button></div></div>'
      + (others.length ? renderRows(others) : '');
  } else {
    body = '<p class="meta">Nothing set. Ask Luna for a timer, alarm or reminder.</p>';
  }
  return '<section class="web-card ' + selection.display + '" aria-label="Dashboard timer card"><header>'
    + '<h3>Timers, alarms &amp; reminders</h3><p class="meta">Dashboard · showing Study phone</p></header>'
    + top + body + '<div class="web-form"><label for="request-' + concept + '">New timer, alarm or reminder (preview)</label>'
    + '<div class="input-row"><input id="request-' + concept + '" value="10 minutes for pasta" disabled>'
    + '<button type="button" disabled>Set</button></div></div></section>';
}

function renderConcept(concept, selection, fixture) {
  const c = concepts[concept];
  return '<article class="concept" data-concept="' + concept + '"><header class="concept-head">'
    + '<p class="eyebrow">Concept ' + c.number + '</p><h2>' + c.name + '</h2><p>' + c.detail + '</p></header>'
    + (selection.surface !== 'web' ? renderFace(concept, selection, fixture) : '')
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
    const names = selection.concept === 'all' ? Object.keys(concepts) : [selection.concept];
    sheet.innerHTML = names.map(name => renderConcept(name, selection, fixture)).join('');
  };
  doc.body.classList.toggle('shot', selection.shot);
  for (const key of Object.keys(options)) form.elements[key].value = selection[key];
  form.addEventListener('change', () => {
    const params = new URLSearchParams(new FormData(form));
    selection = parseParams(params);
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
  concepts, fixtures, parseParams, formatLeft, fractionLeft, groups, renderConcept, interact,
};
