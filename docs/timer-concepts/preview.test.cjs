'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const { concepts, fixtures, parseParams, formatLeft, fractionLeft, groups, renderConcept, interact } = require('./preview.js');

test('fixture URLs accept known options, normalize defaults and reject arbitrary markup', () => {
  assert.deepEqual(parseParams(''), { concept: 'all', state: 'multi', display: 'day', orientation: 'portrait', surface: 'both', shot: false });
  assert.deepEqual(parseParams('?concept=orbit&state=reminder-ring&display=night&orientation=landscape&surface=face&shot=1'),
    { concept: 'orbit', state: 'reminder-ring', display: 'night', orientation: 'landscape', surface: 'face', shot: true });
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
