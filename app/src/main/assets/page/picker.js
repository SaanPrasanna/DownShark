(function () {
  if (window.__dsPicker) window.__dsPicker.end();
  const cover = document.createElement('div'), box = document.createElement('div');
  cover.style.cssText = 'all:initial;position:fixed;inset:0;width:100vw;height:100vh;margin:0;padding:0;border:0;background:transparent;z-index:2147483647;overflow:hidden';
  box.style.cssText = 'all:initial;position:absolute;pointer-events:none;box-sizing:border-box;border:3px solid #ff3d71;background:rgba(255,61,113,.25);border-radius:4px;display:none';
  cover.append(box);
  document.documentElement.append(cover);
  try { cover.popover = 'manual'; cover.showPopover(); } catch (e) { }
  let chosen = null, inner = [];
  const steady = name => typeof name === 'string' && name && name.length < 50 && !/\d{4,}|[a-f\d]{8,}/i.test(name);
  const draw = () => {
    if (!chosen) { box.style.display = 'none'; return; }
    const r = chosen.getBoundingClientRect();
    box.style.display = 'block'; box.style.left = r.left + 'px'; box.style.top = r.top + 'px'; box.style.width = r.width + 'px'; box.style.height = r.height + 'px';
  };
  const usable = e => e && e !== document.documentElement && e !== document.body && !cover.contains(e);
  const same = (a, b) => { const x = a.getBoundingClientRect(), y = b.getBoundingClientRect(); return Math.abs(x.width - y.width) < 2 && Math.abs(x.height - y.height) < 2; };
  const step = e => {
    if (steady(e.id)) return '#' + CSS.escape(e.id);
    let part = e.localName + [...e.classList].filter(steady).slice(0, 3).map(c => '.' + CSS.escape(c)).join('');
    const parent = e.parentElement;
    if (parent && [...parent.children].filter(s => s.matches(part)).length > 1) part += ':nth-of-type(' + ([...parent.children].filter(s => s.localName === e.localName).indexOf(e) + 1) + ')';
    return part;
  };
  const selector = e => {
    let path = '';
    for (let n = e; n && n !== document.documentElement; n = n.parentElement) {
      path = step(n) + (path ? ' > ' + path : '');
      if (!/[#.]/.test(path)) continue;
      const hits = document.querySelectorAll(path);
      if (hits.length === 1 && hits[0] === e) return path;
    }
    return path;
  };
  cover.addEventListener('click', event => {
    event.preventDefault(); event.stopPropagation();
    cover.style.pointerEvents = 'none'; cover.style.visibility = 'hidden';
    const hit = document.elementFromPoint(event.clientX, event.clientY);
    cover.style.pointerEvents = ''; cover.style.visibility = '';
    chosen = usable(hit) ? hit : null; inner = [];
    draw();
  }, true);
  addEventListener('scroll', draw, true); addEventListener('resize', draw);
  const end = () => { removeEventListener('scroll', draw, true); removeEventListener('resize', draw); cover.remove(); delete window.__dsPicker; };
  window.__dsPicker = {
    end,
    wider() { let p = chosen && chosen.parentElement; const before = chosen; while (usable(p) && same(p, before)) p = p.parentElement; if (usable(p)) { inner.push(chosen); chosen = p; draw(); return true; } return false; },
    closer() { if (!inner.length) return false; chosen = inner.pop(); draw(); return true; },
    take() { if (!chosen) return ''; const s = selector(chosen); end(); return s; },
  };
  return true;
})()
