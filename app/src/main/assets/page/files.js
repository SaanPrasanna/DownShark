(function () {
  const port = window['%NAME%'];
  if (!port) return;
  try { delete window['%NAME%']; } catch (e) { }
  const write = JSON.stringify, read = JSON.parse, realFetch = window.fetch, kept = new Map(), names = new Map(), busy = new Map();
  const post = message => port.postMessage(write(message));
  const make = URL.createObjectURL, drop = URL.revokeObjectURL;
  URL.createObjectURL = function (thing) {
    const url = make.call(URL, thing);
    try { if (thing instanceof Blob) kept.set(url, thing); } catch (e) { }
    return url;
  };
  URL.revokeObjectURL = function (url) {
    setTimeout(() => kept.delete(String(url)), 60000);
    return drop.call(URL, url);
  };
  const note = (link, event) => {
    try {
      if (!link.hasAttribute('download')) return;
      if (link.href.startsWith('blob:')) { const url = link.href; names.set(url, link.download); setTimeout(() => { if (!event || !event.defaultPrevented) post({ save: url }); }, 0); }
      else if (link.href.startsWith('data:')) post({ named: link.download, length: link.href.length });
    } catch (e) { }
  };
  document.addEventListener('click', e => { const link = e.composedPath().find(n => n.localName === 'a' && n.href); if (link) note(link, e); }, true);
  const click = HTMLAnchorElement.prototype.click, dispatch = EventTarget.prototype.dispatchEvent;
  HTMLAnchorElement.prototype.click = function () { note(this); return click.call(this); };
  HTMLAnchorElement.prototype.dispatchEvent = function (event) { if (event && event.type === 'click') note(this, event); return dispatch.call(this, event); };

  const find = async (id, url) => {
    let blob = kept.get(url);
    if (!blob) {
      if (!url.startsWith('blob:' + location.origin + '/')) return;
      try { blob = await (await realFetch.call(window, url)).blob(); } catch (e) { return; }
    }
    busy.set(id, blob);
    post({ id, size: blob.size, type: blob.type, name: names.get(url) || blob.name || '' });
  };
  const send = (id, from, length) => {
    const blob = busy.get(id), reader = new FileReader();
    if (!blob) return;
    reader.onload = () => { const text = String(reader.result); post({ id, from, data: text.slice(text.indexOf(',') + 1) }); };
    reader.onerror = () => post({ id, failed: true });
    reader.readAsDataURL(blob.slice(from, from + length));
  };
  port.onmessage = event => {
    const m = read(event.data);
    if (m.find) find(m.id, m.find); else if (m.end) busy.delete(m.id); else send(m.id, m.from, m.length);
  };
  post({ hello: true });
})();
