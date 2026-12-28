const api = window[NAME];
if (!api) return;
try { delete window[NAME]; } catch (e) { }
const web = /^https?:/;
let address = location.href;
if (!web.test(address)) {
  address = (window !== window.top && location.ancestorOrigins && location.ancestorOrigins[0]) || '';
  if (!web.test(address)) return;
}
const ask = (what, text) => { try { return JSON.parse(api.ask(what, address, text)); } catch (e) { return null; } };
const rules = ask('start', '');
if (!rules) return;

for (const [name, ...args] of rules.scripts) {
  const helper = scriptlets[name.replace(/\.js$/, '')];
  if (helper) try { helper(...args); } catch (e) { }
}

const sheet = new CSSStyleSheet();
const attach = () => { try { if (!document.adoptedStyleSheets.includes(sheet)) document.adoptedStyleSheets = [...document.adoptedStyleSheets, sheet]; } catch (e) { } };
const HIDE = '{display:none!important}';
const add = rule => { try { sheet.insertRule(rule, sheet.cssRules.length); } catch (e) { } };
sheet.replaceSync(rules.hide.map(s => s + HIDE).join('\n'));

const STEPS = /^:(has-text|upward|remove|remove-attr|remove-class|style|matches-css|matches-css-before|matches-css-after|matches-attr|matches-path|matches-media|min-text-length|others|xpath|watch-attr|if|if-not)\(/;
const closing = (s, open) => {
  let depth = 0, quote = '';
  for (let i = open; i < s.length; i++) {
    const c = s[i];
    if (c === '\\') { i++; continue; }
    if (quote) { if (c === quote) quote = ''; continue; }
    if (c === '"' || c === "'") { if (s.indexOf(c, i + 1) > 0) quote = c; } else if (c === '(') depth++; else if (c === ')' && --depth === 0) return i;
  }
  return -1;
};
const compile = text => {
  const steps = []; let css = '', i = 0, quote = '';
  const flush = () => { if (css.trim()) steps.push(['css', /[>+~\s]$/.test(css) ? css + '*' : css]); css = ''; };
  while (i < text.length) {
    const c = text[i];
    if (quote || c !== ':') {
      if (c === '\\') { css += c + (text[i + 1] || ''); i += 2; continue; }
      if (quote) { if (c === quote) quote = ''; } else if (c === '"' || c === "'") quote = c;
      css += c; i++; continue;
    }
    const rest = text.slice(i), own = STEPS.exec(rest), nested = /^:(has|not|is)\(/.exec(rest);
    if (!own && !nested) { css += c; i++; continue; }
    const open = i + (own || nested)[0].length - 1, end = closing(text, open);
    if (end < 0) return null;
    const arg = text.slice(open + 1, end);
    if (own) { flush(); steps.push([own[1], arg]); }
    else if (!/:(has-text|upward|matches-|min-text-length|xpath|if)/.test(arg)) css += text.slice(i, end + 1);
    else { const inner = compile(arg); if (!inner) return null; flush(); steps.push([{ has: 'if', not: 'is-not', is: 'is' }[nested[1]], inner]); }
    i = end + 1;
  }
  flush();
  return steps.map(([k, a]) => (k === 'if' || k === 'if-not') && typeof a === 'string' ? [k, compile(a)] : [k, a]);
};
const matcher = text => {
  const m = /^\/(.*)\/([a-z]*)$/s.exec(text = text.trim().replace(/^(["'])(.*)\1$/s, '$2'));
  if (m) { const r = new RegExp(m[1], m[2].replace('g', '')); return v => r.test(v); }
  return null;
};
const select = (from, css) => {
  if (from === document) return [...document.querySelectorAll(css)];
  const t = css.trimStart();
  if (/^[+~]/.test(t)) { const p = from.parentElement; return p ? [...p.querySelectorAll(`:scope > :nth-child(${[...p.children].indexOf(from) + 1}) ${t}`)] : []; }
  if (t !== css || t[0] === '>') return [...from.querySelectorAll(':scope ' + css)];
  return from.matches(css) ? [from] : [];
};
const flat = lists => [...new Set(lists.flat())];
const run = (steps, start, self) => {
  let nodes = [start], first = true;
  for (const [kind, arg] of steps) {
    if (!nodes.length) break;
    const elements = () => first && start === document ? [...document.querySelectorAll('*')] : nodes;
    const keep = test => { nodes = elements().filter(n => n.nodeType === 1 && test(n)); };
    const css = pseudo => { const at = arg.indexOf(':'), name = arg.slice(0, at).trim(), want = arg.slice(at + 1).trim(), test = matcher(want) || (v => v === want); keep(n => test(getComputedStyle(n, pseudo).getPropertyValue(name))); };
    switch (kind) {
      case 'css': nodes = flat(nodes.map(n => start !== document && first && !self && !/^\s*[>+~]/.test(arg) ? [...n.querySelectorAll(arg)] : select(n, arg))); break;
      case 'has-text': { const want = arg.trim().replace(/^(["'])(.*)\1$/s, '$2'), test = matcher(arg) || (v => v.includes(want)); keep(n => test(n.textContent)); break; }
      case 'min-text-length': keep(n => n.textContent.length >= +arg); break;
      case 'matches-css': css(null); break;
      case 'matches-css-before': css('::before'); break;
      case 'matches-css-after': css('::after'); break;
      case 'matches-path': { const test = matcher(arg) || (v => v.includes(arg)); if (!test(location.pathname + location.search)) nodes = []; break; }
      case 'matches-media': if (!matchMedia(arg).matches) nodes = []; break;
      case 'matches-attr': {
        const at = arg.indexOf('='), strip = t => t.trim().replace(/^"(.*)"$/s, '$1'), name = strip(at < 0 ? arg : arg.slice(0, at)), value = at < 0 ? null : strip(arg.slice(at + 1));
        const nameIs = matcher(name) || (v => v === name), valueIs = value === null ? () => true : matcher(value) || (v => v === value);
        keep(n => [...n.attributes].some(a => nameIs(a.name) && valueIs(a.value))); break;
      }
      case 'upward': nodes = flat(nodes.map(n => { if (/^\d+$/.test(arg)) { for (let k = +arg; k > 0 && n; k--) n = n.parentElement; return n ? [n] : []; } const p = n.parentElement && n.parentElement.closest(arg); return p ? [p] : []; })); break;
      case 'xpath': nodes = flat(nodes.map(n => { const r = document.evaluate(arg, n, null, XPathResult.UNORDERED_NODE_SNAPSHOT_TYPE, null), out = []; for (let k = 0; k < r.snapshotLength; k++) { const x = r.snapshotItem(k); if (x.nodeType === 1) out.push(x); } return out; })); break;
      case 'if': keep(n => run(arg, n).length > 0); break;
      case 'if-not': keep(n => run(arg, n).length === 0); break;
      case 'is': keep(n => run(arg, n, true).length > 0); break;
      case 'is-not': keep(n => run(arg, n, true).length === 0); break;
      case 'others': { const kept = nodes, out = new Set(); for (const n of kept) for (let p = n; p && p !== document.body && p.parentElement; p = p.parentElement) for (const s of p.parentElement.children) if (!kept.some(k => s === k || s.contains(k))) out.add(s); nodes = [...out]; break; }
    }
    if (kind !== 'matches-path' && kind !== 'matches-media' && kind !== 'watch-attr') first = false;
  }
  return first ? [] : nodes.filter(n => n.nodeType === 1);
};
const ACTIONS = { 'remove': 1, 'style': 1, 'remove-attr': 1, 'remove-class': 1 };
const closer = [];
for (const text of rules.procedural) {
  let steps; try { steps = compile(text); } catch (e) { }
  if (!steps || !steps.length) continue;
  const last = steps[steps.length - 1], action = ACTIONS[last[0]] ? steps.pop() : null;
  if (steps.length === 1 && steps[0][0] === 'css' && action && action[0] === 'style') add(`${steps[0][1]}{${action[1].replace(/\s*(!important)?\s*(;|$)/g, (m, i, e) => m.trim() || i ? ' !important' + e : m)}}`);
  else if (steps.length) closer.push({ steps, action, done: new WeakSet() });
}
attach();
const look = () => {
  for (const rule of closer) try {
    for (const n of run(rule.steps, document)) {
      const [kind, arg] = rule.action || ['hide'];
      if (kind === 'remove') { n.remove(); continue; }
      if (kind === 'remove-attr') { const test = matcher(arg); for (const a of [...n.attributes]) if (test ? test(a.name) : a.name === arg) n.removeAttribute(a.name); continue; }
      if (kind === 'remove-class') { const test = matcher(arg); for (const c of [...n.classList]) if (test ? test(c) : c === arg) n.classList.remove(c); continue; }
      if (rule.done.has(n)) continue;
      rule.done.add(n);
      if (kind === 'hide') n.style.setProperty('display', 'none', 'important');
      else for (const d of arg.split(';')) { const at = d.indexOf(':'); if (at > 0) n.style.setProperty(d.slice(0, at).trim(), d.slice(at + 1).replace('!important', '').trim(), 'important'); }
    }
  } catch (e) { }
};

const seen = new Set(); let fresh = [], waiting = [document], timer = 0, looked = 0, cost = 0;
const note = name => { if (name && !seen.has(name)) { seen.add(name); fresh.push(name); } };
const inspect = n => {
  if (rules.generic) { if (n.id && typeof n.id === 'string') note('#' + n.id.trim()); if (n.classList) for (const c of n.classList) note('.' + c); }
  if (n.localName === 'iframe' && web.test(n.src) && ask('frame', n.src)) n.style.setProperty('display', 'none', 'important');
};
const work = () => {
  timer = 0;
  const roots = waiting; waiting = [];
  for (const r of roots) { if (r.nodeType === 1) inspect(r); for (const n of r.querySelectorAll(rules.generic ? '[id],[class],iframe' : 'iframe')) inspect(n); }
  if (fresh.length) { const found = ask('names', fresh.join('\n')); fresh = []; if (found) for (const s of found) add(s + HIDE); }
  attach();
  if (closer.length) {
    const now = performance.now();
    if (now - looked > cost * 10) { look(); looked = performance.now(); cost = looked - now; } else later(cost * 10);
  }
};
const later = wait => { if (!timer) timer = setTimeout(work, wait); };
new MutationObserver(list => {
  for (const m of list) if (m.type === 'attributes') waiting.push(m.target); else for (const n of m.addedNodes) if (n.nodeType === 1) waiting.push(n);
  if (waiting.length) later(document.readyState === 'loading' ? 30 : 100);
}).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'id'] });
document.addEventListener('DOMContentLoaded', () => { waiting.push(document); later(0); });
document.addEventListener('error', e => { const n = e.target; if (n && n.localName === 'img' && web.test(n.src) && ask('image', n.src)) n.style.setProperty('display', 'none', 'important'); }, true);
