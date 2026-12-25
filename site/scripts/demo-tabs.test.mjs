import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

const resources = '../../sqlapp-command/src/main/resources/dev/sqlapp/data/db/command/html/';

function group(ids) {
  const panels = ids.map(id => ({ id, contains: () => false, setAttribute() {} }));
  const entries = panels.map((panel, index) => {
    const classes = new Set(index === 0 ? ['default'] : []);
    return {
      attributes: {}, listeners: {},
      parentElement: {
        setAttribute() {},
        classList: {
          contains: name => classes.has(name),
          toggle: (name, active) => active ? classes.add(name) : classes.delete(name)
        }
      },
      getAttribute: name => name === 'href' ? '#' + panel.id : null,
      setAttribute(name, value) { this.attributes[name] = value; },
      addEventListener(name, listener) { this.listeners[name] = listener; },
      focus() { this.focused = true; }
    };
  });
  const content = { children: panels, classList: { contains: name => name === 'tab-content' } };
  const nav = { setAttribute() {}, querySelectorAll: () => entries };
  return {
    panels, entries, content,
    nextElementSibling: null,
    parentElement: { hasAttribute: () => false },
    querySelector: selector => selector === ':scope > .nav' ? nav : content
  };
}

function navigation(groups, hash = '') {
  const layout = fs.readFileSync(new URL(resources + 'basicDetailLayout.html', import.meta.url), 'utf8');
  assert.ok(layout.includes('include(incNavigationScript.html)'), 'detail pages must include the tested navigation');
  const source = fs.readFileSync(new URL(resources + 'incNavigationScript.html', import.meta.url), 'utf8');
  const scripts = [...source.matchAll(/<script>([\s\S]*?)<\/script>/g)];
  assert.equal(scripts.length, 1);
  const listeners = {};
  const context = {
    document: { querySelectorAll: selector => selector === '.tabs' ? groups : [] },
    window: { addEventListener: (name, listener) => { listeners[name] = listener; } },
    location: { hash }
  };
  vm.runInNewContext(scripts[0][1], context);
  return { context, listeners };
}

test('detail navigation initializes every group and preserves independent hash selections without globals', () => {
  const first = group(['columns', 'indexes']);
  const second = group(['incoming', 'outgoing']);
  const { context, listeners } = navigation([first, second], '#outgoing');
  assert.deepEqual(first.panels.map(panel => panel.hidden), [false, true]);
  assert.deepEqual(second.panels.map(panel => panel.hidden), [true, false]);
  context.location.hash = '#indexes';
  listeners.hashchange();
  assert.deepEqual(first.panels.map(panel => panel.hidden), [true, false]);
  assert.deepEqual(second.panels.map(panel => panel.hidden), [true, false]);
  assert.equal(first.entries[1].attributes['aria-selected'], 'true');
  assert.equal(first.entries[0].tabIndex, -1);
  assert.equal(new Set([...first.entries, ...second.entries].map(link => link.id)).size, 4);
  assert.deepEqual(Object.keys(context).sort(), ['document', 'location', 'window']);
  context.location.hash = '#%invalid';
  assert.doesNotThrow(listeners.hashchange);
  context.location.hash = '';
  listeners.hashchange();
  for (const tabs of [first, second]) assert.deepEqual(tabs.panels.map(panel => panel.hidden), [false, true]);
});

test('detail navigation activates nested ancestors and supports keyboard and click navigation', () => {
  const parent = group(['overview', 'relations']);
  const child = group(['incoming', 'outgoing']);
  parent.panels[1].contains = element => element === child.content;
  const { context, listeners } = navigation([parent, child]);
  context.location.hash = '#outgoing';
  listeners.hashchange();
  assert.equal(parent.panels[1].hidden, false);
  assert.equal(child.panels[1].hidden, false);
  let prevented = 0;
  child.entries[1].listeners.keydown({ key: 'Home', preventDefault: () => prevented++ });
  assert.equal(child.panels[0].hidden, false);
  assert.equal(child.entries[0].focused, true);
  assert.equal(context.location.hash, 'incoming');
  child.entries[1].listeners.click({ button: 0, preventDefault: () => prevented++ });
  assert.equal(child.panels[1].hidden, false);
  assert.equal(context.location.hash, 'outgoing');
  child.entries[0].listeners.click({ button: 0, ctrlKey: true, preventDefault: () => prevented++ });
  assert.equal(child.panels[1].hidden, false, 'modified clicks remain ordinary browser navigation');
  assert.equal(prevented, 2);
});
