'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const preview = require('./preview.js');
const { concepts, fixtures, parseParams, formatLeft, fractionLeft, groups, renderConcept, interact } = preview;

test('fixture URLs accept known options, normalize defaults and reject arbitrary markup', () => {
  assert.deepEqual(parseParams(''), { concept: 'all', state: 'multi', display: 'day', orientation: 'portrait', device: 'phone', surface: 'both', shot: false });
  assert.deepEqual(parseParams('?concept=orbit&state=reminder-ring&display=night&orientation=landscape&surface=face&shot=1'),
    { concept: 'orbit', state: 'reminder-ring', display: 'night', orientation: 'landscape', device: 'phone', surface: 'face', shot: true });
  assert.equal(parseParams('?device=tablet&concept=auto').device, 'tablet');
  assert.equal(parseParams('?device=watch').device, 'phone');
  assert.equal(parseParams('?state=__proto__&concept=%3Cscript%3E').state, 'multi');
  assert.equal(parseParams('?state=__proto__&concept=%3Cscript%3E').concept, 'all');
});

test('countdown rounding and long durations stay non-negative without wrapping at one hour', () => {
  const cases = [[-1, '00:00'], [0, '00:00'], [1, '00:01'], [599999, '10:00'],
    [3599000, '59:59'], [3599999, '1:00:00'], [443696000, '123:14:56'], [NaN, '00:00']];
  for (const [ms, value] of cases) assert.equal(formatLeft(ms), value);
});

test('arc handles absent/zero duration and clamps snapshot progress', () => {
  for (const [item, value] of [[undefined, 0], [{ duration: 0, remaining: 1 }, 0], [{ duration: 10, remaining: -1 }, 0],
    [{ duration: 10, remaining: 4 }, 0.4], [{ duration: 10, remaining: 25 }, 1]]) {
    assert.equal(fractionLeft(item), value);
  }
});

test('leading countdown wins over scheduled items regardless of input position', () => {
  const [timer, second, reminder, alarm] = fixtures.multi.items;
  assert.deepEqual(groups([reminder, timer, alarm, second]), {
    primary: timer, others: [reminder, alarm, second], running: [timer, second], scheduled: [reminder, alarm],
  });
  assert.equal(groups(fixtures.scheduled.items).primary, reminder);
  assert.equal(groups([]).primary, undefined);
});

test('each concept covers the complete dark/normal, portrait/landscape, face/web fixture matrix', () => {
  for (const concept of Object.keys(concepts)) for (const fixture of Object.values(fixtures)) {
    for (const display of ['day', 'night']) for (const orientation of ['portrait', 'landscape']) {
      const both = renderConcept(concept, { display, orientation, surface: 'both' }, fixture);
      const face = renderConcept(concept, { display, orientation, surface: 'face' }, fixture);
      const web = renderConcept(concept, { display, orientation, surface: 'web' }, fixture);
      assert.match(both, new RegExp('face-' + orientation));
      assert.match(face, /aria-label="Luna face"/);
      assert.doesNotMatch(face, /aria-label="Dashboard timer card"/);
      assert.match(web, /aria-label="Dashboard timer card"/);
      assert.doesNotMatch(web, /aria-label="Luna face"/);
      assert.equal((both.match(/data-action="stop"/g) || []).length, fixture.ring ? 2 : 0);
      assert.equal((web.match(/data-action="cancel"/g) || []).length, fixture.items.length);
      assert.doesNotMatch(both, /undefined|NaN/);
      if (fixture.standby === 'black') assert.doesNotMatch(face, /Pasta|class="eyes"/);
      if (fixture.standby === 'clock') assert.match(face, /standby-clock.*22:41/);
      if (fixture === fixtures.stress) assert.match(face, /class="value long">123:14:56/);
    }
  }
});

test('countdown at zero does not invent an alert; real alerts override standby', () => {
  const selection = parseParams('?surface=face');
  const [timer] = fixtures.running.items;
  assert.match(renderConcept('poster', selection, { items: [{ ...timer, remaining: 0 }] }), /00:00/);
  assert.doesNotMatch(renderConcept('poster', selection, { items: [{ ...timer, remaining: 0 }] }), /data-action="stop"/);
  assert.match(renderConcept('poster', selection, { ...fixtures.ring, standby: 'black' }), /Time’s up/);
});

test('Stop clears only the active alert, Cancel targets one queued ID, and fixture remains reusable', () => {
  const fixture = fixtures.ring;
  assert.equal(interact(fixture, 'cancel', 'absent'), fixture);
  const stopped = interact(fixture, 'stop');
  assert.equal(stopped.ring, undefined);
  assert.equal(stopped.items, fixture.items);
  const cancelled = interact(fixture, 'cancel', 'tea');
  assert.deepEqual(cancelled.items.map(t => t.id), ['bins', 'wake']);
  assert.equal(cancelled.ring, fixture.ring);
  assert.equal(fixture.items.length, 3);
  assert.equal(fixture.ring.label, 'Pasta');
});

test('fixture labels and IDs are escaped in text, controls and attributes', () => {
  const item = { ...fixtures.running.items[0], id: 'a" x="y', label: '<b>Label & text</b>' };
  const page = renderConcept('poster', parseParams(''), { items: [item] });
  assert.doesNotMatch(page, /<b>Label/);
  assert.match(page, /&lt;b&gt;Label &amp; text&lt;\/b&gt;/);
  assert.match(page, /data-id="a&quot; x=&quot;y"/);
});

test('proposed day and night palette keeps main text, captions and Stop ink at least 4.5:1', () => {
  const { readFileSync } = require('node:fs');
  const css = readFileSync(require('node:path').join(__dirname, 'preview.css'), 'utf8');
  function tokens(block) {
    return Object.fromEntries([...block.matchAll(/--([a-z]+):\s*#([0-9a-f]{6})\b/g)].map(([, key, hex]) => [key, hex]));
  }
  function luminance(hex) {
    return [0, 2, 4].map(i => parseInt(hex.slice(i, i + 2), 16) / 255)
      .map(c => c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4)
      .reduce((sum, c, i) => sum + c * [0.2126, 0.7152, 0.0722][i], 0);
  }
  const contrast = (a, b) => {
    const [high, low] = [luminance(a), luminance(b)].sort((x, y) => y - x);
    return (high + 0.05) / (low + 0.05);
  };
  const day = tokens(css.match(/:root\s*\{([^}]+)\}/)[1]);
  const night = { ...day, ...tokens(css.match(/\.night\s*\{([^}]+)\}/)[1]) };
  for (const [mode, palette] of [['day', day], ['night', night]]) {
    for (const ink of ['ink', 'muted', 'amber']) for (const surface of ['bg', 'surface']) {
      assert.ok(contrast(palette[ink], palette[surface]) >= 4.5, mode + ' ' + ink + ' on ' + surface);
    }
    assert.ok(contrast('000000', palette.amber) >= 4.5, mode + ' Stop text');
  }
});

// --- final design system: one set of tokens, three views, checked against style.md ----------------

const { readFileSync, existsSync } = require('node:fs');
const { join } = require('node:path');
const { tokens, metrics, frames, eyeFrames, maxRows, autoView, valueEm, sceneOf, plan, legibility } = preview;
const css = readFileSync(join(__dirname, 'preview.css'), 'utf8');
const style = readFileSync(join(__dirname, '..', '..', 'style.md'), 'utf8');
const timerStyle = style.slice(style.indexOf('## Timer views'), style.indexOf('### Local model memory card'));
const views = Object.keys(concepts);
const tokenBlocks = { root: css.match(/:root\s*\{([^}]+)\}/)[1], night: css.match(/\.night\s*\{([^}]+)\}/)[1] };
function declarations(block) {
  return [...block.matchAll(/--([a-z0-9-]+):\s*([^;]+);/g)].map(([, name, value]) => [name, value.trim()]);
}
function luminance(hex) {
  return [0, 2, 4].map(i => parseInt(hex.slice(i, i + 2), 16) / 255)
    .map(c => c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4)
    .reduce((sum, c, i) => sum + c * [0.2126, 0.7152, 0.0722][i], 0);
}
function contrast(a, b) {
  const [high, low] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (high + 0.05) / (low + 0.05);
}
/** The row of a style.md table whose first cell is `name`. */
function styleRow(name) {
  return timerStyle.split('\n').find(line => line.startsWith('| `' + name + '` |'));
}
const overlap = (a, b) => a.x < b.x + b.w - 0.01 && b.x < a.x + a.w - 0.01 && a.y < b.y + b.h - 0.01 && b.y < a.y + a.h - 0.01;

test('the automatic view follows orientation and clock standby; ringing wakes into the awake views', () => {
  assert.equal(autoView('portrait', ''), 'poster');
  assert.equal(autoView('landscape', ''), 'split');
  assert.equal(autoView('portrait', 'clock'), 'orbit');
  assert.equal(autoView('landscape', 'clock'), 'orbit');
  assert.equal(autoView('portrait', 'black'), 'poster');
  const selection = { ...parseParams('?surface=face&orientation=landscape'), concept: 'auto' };
  assert.match(renderConcept('auto', selection, fixtures.multi), /class="face split /);
  assert.match(renderConcept('auto', selection, fixtures.clock), /class="face orbit /);
  assert.match(renderConcept('auto', selection, { ...fixtures.ring, standby: 'clock' }), /class="face split .*ringing/);
});

test('layout keeps the face clear: nothing overlaps the eyes, leaves the screen or outgrows its box', () => {
  const sizes = { phone: [undefined, [360, 640]], tablet: [undefined] };
  for (const view of views) for (const device of Object.keys(frames)) for (const size of sizes[device]) {
    for (const orientation of ['portrait', 'landscape']) for (const [name, fixture] of Object.entries(fixtures)) {
      const scene = sceneOf(fixture);
      const p = plan(view, device, orientation, scene, size);
      const where = [view, device, size ?? 'reference', orientation, name].join(' ');
      const frame = { x: 0, y: 0, w: p.W, h: p.H };
      const inside = r => r.x >= -0.01 && r.y >= -0.01 && r.x + r.w <= frame.w + 0.01 && r.y + r.h <= frame.h + 0.01;
      if (scene.standby === 'black') { assert.equal(p.board ?? p.eyes ?? p.clock, undefined, where); continue; }
      for (const key of ['eyes', 'board', 'stop', 'quiet']) if (p[key]) assert.ok(inside(p[key]), where + ' ' + key + ' on screen');
      if (scene.hero === 'none') { assert.equal(p.board, undefined, where); assert.deepEqual(p.face, frame, where + ' face untouched'); continue; }
      assert.ok(p.board.w > 0 && p.board.h > 0, where);
      if (p.eyes) {
        assert.ok(!overlap(p.eyes, p.board), where + ' board clear of eyes');
        if (p.stop) assert.ok(!overlap(p.eyes, p.stop), where + ' Stop clear of eyes');
      }
      if (p.stop) {
        assert.ok(p.stop.h >= 48 && p.stop.w >= 200, where + ' Stop target');
        if (view === 'poster') assert.ok(!overlap(p.stop, p.board), where + ' Stop below the headline');
        assert.equal(p.rows, 0, where + ' no queue rows while ringing');
      } else assert.equal(scene.hero, 'value', where);
      const width = p.dial ? p.dial.d * metrics.dialChord : p.board.w;
      if (p.dial) assert.ok(inside({ x: p.dial.x, y: p.dial.y, w: p.dial.d, h: p.dial.d }), where + ' dial on screen');
      if (scene.timeLike) assert.ok(valueEm(scene.text) * p.fs <= width + 0.01, where + ' value fits its width');
      else assert.ok(p.fs >= tokens[device].alertMin && p.fs <= tokens[device].alert, where + ' alert size');
      assert.ok(p.rows >= 0 && p.hidden >= 0 && p.rows + p.hidden + (p.clockRows ?? 0) === scene.rest.length, where + ' every queued item is counted');
      if (scene.timeLike && scene.text.length === 5 && !p.ringing) assert.ok(p.fs >= tokens[device].valueMin, where + ' mm:ss keeps its minimum size: ' + p.fs);
    }
  }
  // Poster in portrait is the only view that does not move the eyes at all.
  for (const device of Object.keys(frames)) {
    const p = plan('poster', device, 'portrait', sceneOf(fixtures.multi));
    assert.deepEqual(p.face, { x: 0, y: 0, w: p.W, h: p.H });
  }
});

test('legibility: the digits reach the distance targets listed in style.md', () => {
  const home = [['poster', 'phone', 'portrait', 'running'], ['split', 'phone', 'landscape', 'running'],
    ['orbit', 'phone', 'portrait', 'clock'], ['orbit', 'phone', 'landscape', 'clock'],
    ['poster', 'tablet', 'portrait', 'running'], ['split', 'tablet', 'landscape', 'running'],
    ['orbit', 'tablet', 'portrait', 'clock'], ['orbit', 'tablet', 'landscape', 'clock']];
  for (const [view, device, orientation, state] of home) {
    const p = plan(view, device, orientation, sceneOf(fixtures[state]));
    const near = legibility(p.fs, 3), far = legibility(p.fs, 5);
    assert.ok(near.arcmin >= (view === 'orbit' && device === 'phone' ? 10 : 16), [view, device, orientation, near.arcmin].join(' '));
    const row = '| ' + [concepts[view].name, device + ' ' + orientation, p.fs + ' sp', near.mm.toFixed(1) + ' mm',
      near.arcmin.toFixed(1) + '′', far.arcmin.toFixed(1) + '′'].join(' | ') + ' |';
    assert.ok(timerStyle.includes(row), 'style.md legibility row: ' + row);
  }
});

test('paused is marked by more than colour, never leads over a running countdown and offers no Stop', () => {
  const face = parseParams('?surface=face');
  for (const view of views) {
    const paused = renderConcept(view, face, fixtures.paused);
    assert.match(paused, /class="face [^"]*\bpaused\b/);
    assert.match(paused, /<span class="kind"><i class="pause" aria-hidden="true"><\/i>Paused<\/span>/);
    assert.doesNotMatch(paused, /data-action="stop"/);
    const busy = renderConcept(view, face, fixtures.busy);
    assert.doesNotMatch(busy, /class="face [^"]*\bpaused\b/);
    assert.match(busy, /<span class="kind">Timer<\/span><span class="value">03:42<\/span>/);
  }
  assert.equal(groups(fixtures.busy.items).primary.id, 'pasta');
  assert.equal(groups([fixtures.busy.items[2], fixtures.busy.items[1]]).primary.id, 'tea');
  assert.deepEqual(preview.queueOrder(fixtures.busy.items).map(t => t.id), ['pasta', 'tea', 'eggs', 'bins', 'wake']);
  assert.match(renderConcept('split', face, fixtures.busy), /<li class="paused"><span>Eggs<\/span><b><i class="pause" aria-hidden="true"><\/i>01:34<\/b>/);
  assert.match(renderConcept('split', parseParams('?surface=web'), fixtures.busy), /Paused · 01:34 left/);
});

test('ringing shows what matters: a timer says so, an alarm its time, a reminder its text; the queue becomes a count', () => {
  const face = parseParams('?surface=face');
  for (const view of views) {
    assert.match(renderConcept(view, face, fixtures.ring), /<span class="kind">Timer<\/span><span class="value alert">Time’s up<\/span>/);
    assert.match(renderConcept(view, face, fixtures['alarm-ring']), /<span class="kind">Alarm<\/span><span class="value alert">07:00<\/span>.*<span class="label">Wake up<\/span>/);
    const reminder = renderConcept(view, face, fixtures['reminder-ring']);
    assert.match(reminder, /<span class="value alert">Put the bins out<\/span>.*<span class="label">19:30<\/span>/);
    assert.match(reminder, /<span class="meta">\+2 more<\/span>/);
    assert.doesNotMatch(reminder, /class="rows"|class="bar"/);
  }
  // Scheduled items never take the hero position: the face stays the face, with one quiet line.
  const scheduled = renderConcept('poster', face, fixtures.scheduled);
  assert.match(scheduled, /class="quiet"/);
  assert.doesNotMatch(scheduled, /class="board|class="value/);
});

test('style.md lists every colour, size, type and motion token the preview uses', () => {
  assert.ok(timerStyle.length > 1000, 'style.md has a "Timer views" section');
  const night = Object.fromEntries(declarations(tokenBlocks.night));
  for (const [name, value] of declarations(tokenBlocks.root)) {
    const row = styleRow('--' + name);
    assert.ok(row, 'style.md row for --' + name);
    assert.ok(row.toLowerCase().includes('`' + value.toLowerCase() + '`'), '--' + name + ' value ' + value + ' in: ' + row);
    if (night[name]) assert.ok(row.toLowerCase().includes('`' + night[name] + '`'), '--' + name + ' dim value in: ' + row);
  }
  for (const name of Object.keys(tokens.phone)) {
    assert.ok(timerStyle.includes('| `' + name + '` | ' + tokens.phone[name] + ' | ' + tokens.tablet[name] + ' |'), 'style.md scale row for ' + name);
  }
  assert.deepEqual(Object.keys(tokens.tablet), Object.keys(tokens.phone));
  for (const [name, value] of Object.entries(metrics)) {
    assert.ok(timerStyle.includes('| `' + name + '` | ' + value + ' |'), 'style.md metric row for ' + name);
  }
  for (const view of views) for (const orientation of ['portrait', 'landscape']) {
    const row = '| ' + concepts[view].name + ' | ' + orientation + ' | ' + eyeFrames[view][orientation].join(', ') + ' | ' + maxRows[view][orientation] + ' |';
    assert.ok(timerStyle.includes(row), 'style.md frame row: ' + row);
  }
  for (const [device, [short, long]] of Object.entries(frames)) assert.ok(timerStyle.includes(short + ' × ' + long + ' dp'), device + ' reference frame');
});

test('preview.css keeps literal colours, lengths and durations inside the token blocks', () => {
  const rest = css.replace(/\/\*[\s\S]*?\*\//g, '').replace(/:root\s*\{[^}]+\}/, '').replace(/\.night\s*\{[^}]+\}/, '');
  assert.doesNotMatch(rest, /#[0-9a-f]{3,8}\b/i);
  const rules = rest.replace(/@(container|media)[^{]+\{/g, '');
  assert.deepEqual(rules.match(/\b\d*\.?\d+(px|ms|s|em|rem|pt)\b/g) ?? [], []);
  for (const [, , length] of rest.matchAll(/@(container|media)[^{]*?(\d+)px/g)) assert.ok(timerStyle.includes(length + ' px'), 'breakpoint ' + length);
  // Every custom property that is read is defined: in a token block, by preview.js or locally.
  const defined = new Set([...declarations(tokenBlocks.root), ...declarations(tokenBlocks.night)].map(([name]) => name));
  const kebab = name => name.replace(/[A-Z]/g, c => '-' + c.toLowerCase());
  for (const name of [...Object.keys(tokens.phone), ...Object.keys(metrics)]) defined.add(kebab(name));
  for (const name of ['w', 'h', 'x', 'y', 'bw', 'bh', 'ew', 'eh', 'eg', 'eglow', 'fs', 'd', 'left', 'dp', 'progress-ink']) defined.add(name);
  for (const [, name] of rest.matchAll(/var\(--([a-z0-9-]+)/g)) assert.ok(defined.has(name), 'undefined custom property --' + name);
});

test('style.md contrast table matches the computed ratios and meets WCAG AA', () => {
  const day = Object.fromEntries(declarations(tokenBlocks.root).filter(([, v]) => /^#[0-9a-f]{6}$/.test(v)).map(([k, v]) => [k, v.slice(1)]));
  const dim = { ...day, ...Object.fromEntries(declarations(tokenBlocks.night).map(([k, v]) => [k, v.slice(1)])) };
  const rows = [...timerStyle.matchAll(/^\| `--([a-z]+)` on `--([a-z]+)` \| ([\d.]+) \| ([\d.]+) \| (4\.5|3|–) \|/gm)];
  const listed = new Set(rows.map(([, ink, ground]) => ink + '/' + ground));
  for (const pair of ['ink/bg', 'ink/surface', 'muted/bg', 'muted/surface', 'amber/bg', 'amber/surface', 'onamber/amber',
    'cyan/bg', 'cyan/surface', 'cyan/line', 'muted/line', 'line/bg', 'line/surface']) assert.ok(listed.has(pair), 'contrast row ' + pair);
  for (const [, ink, ground, normal, dimmed, minimum] of rows) {
    assert.equal(contrast(day[ink], day[ground]).toFixed(2), normal, ink + ' on ' + ground + ' normal');
    assert.equal(contrast(dim[ink], dim[ground]).toFixed(2), dimmed, ink + ' on ' + ground + ' dim');
    if (minimum !== '–') for (const ratio of [normal, dimmed]) assert.ok(Number(ratio) >= Number(minimum), ink + ' on ' + ground + ' ≥ ' + minimum);
  }
});

test('the Compose proposal only touches app sources and carries the same tokens', () => {
  const file = join(__dirname, 'compose-proposal.patch');
  assert.ok(existsSync(file), 'compose-proposal.patch exists');
  const patch = readFileSync(file, 'utf8');
  const targets = [...patch.matchAll(/^\+\+\+ b\/(.+)$/gm)].map(([, path]) => path.trim());
  assert.ok(targets.length >= 2);
  for (const path of targets) assert.match(path, /^app\/src\/(main|test)\/java\/dev\/trinity\//);
  const added = patch.split('\n').filter(line => line.startsWith('+') && !line.startsWith('+++')).join('\n');
  const colours = [...added.matchAll(/Color\(0xFF([0-9A-Fa-f]{6})\)/g)].map(([, hex]) => hex.toLowerCase());
  assert.ok(colours.length >= 10);
  for (const hex of colours) assert.ok(timerStyle.toLowerCase().includes('`#' + hex + '`'), 'patch colour #' + hex + ' is a style.md timer token');
  const scale = name => Object.fromEntries([...added.match(new RegExp(name + ' = TimerScale\\(([^)]+)\\)'))[1].matchAll(/(\w+) = (\d+)/g)].map(([, k, v]) => [k, Number(v)]));
  assert.deepEqual(scale('PhoneScale'), tokens.phone);
  assert.deepEqual(scale('TabletScale'), tokens.tablet);
  const constants = Object.fromEntries([...added.matchAll(/const val (\w+) = ([\d.]+)f/g)].map(([, k, v]) => [k, Number(v)]));
  for (const [name, value] of Object.entries(metrics)) assert.equal(constants[name], value, 'TimerMetrics.' + name);
});
