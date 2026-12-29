(function (script) {
  const META = %META%, KEY = '%KEY%', bridge = window['%BRIDGE%'], channel = window['%CHANNEL%'];
  try { delete window['%CHANNEL%']; } catch (e) { }
  if (META.noFrames && window !== window.top) return;
  const address = location.href.split('#')[0];
  const hits = rules => rules.some(r => { try { return new RegExp(r[0], r[1]).test(address); } catch (e) { return false; } });
  if (!bridge || !hits(META.on) || hits(META.off)) return;

  const write = JSON.stringify, read = JSON.parse, Reply = window.Response, Data = window.Blob, Decoder = window.TextDecoder, code = window.btoa, plain = window.atob, page = window;
  const post = message => { if (channel) channel.postMessage(write(message)); };
  const call = (what, a, b) => bridge.call(KEY, what, a === undefined ? '' : String(a), b === undefined ? '' : b);
  const open = new Map(), commands = new Map(), watchers = new Map();
  let count = 0;

  const bytesOf = text => { const raw = plain.call(page, text), out = new Uint8Array(raw.length); for (let i = 0; i < raw.length; i++) out[i] = raw.charCodeAt(i); return out; };
  const textOf = bytes => { let s = ''; for (let i = 0; i < bytes.length; i += 32768) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 32768)); return code.call(page, s); };

  const answer = (details, m) => {
    const type = /^content-type:\s*(.*)$/im.exec(m.headers || ''), mime = type ? type[1].trim() : '';
    const result = { readyState: 4, status: m.status || 0, statusText: m.reason || '', responseHeaders: m.headers || '', finalUrl: m.url || details.url, context: details.context, error: m.error };
    if (m.data !== undefined) {
      const bytes = bytesOf(m.data), kind = details.responseType;
      if (kind === 'arraybuffer') result.response = bytes.buffer;
      else if (kind === 'blob') result.response = new Data([bytes], { type: mime });
      else {
        const charset = /charset=["']?([\w-]+)/i.exec(details.overrideMimeType || mime);
        let text; try { text = new Decoder(charset ? charset[1] : 'utf-8').decode(bytes); } catch (e) { text = new Decoder().decode(bytes); }
        result.responseText = text;
        if (kind === 'json') { try { result.response = read(text); } catch (e) { result.response = null; } }
        else if (kind === 'document') result.response = result.responseXML = new DOMParser().parseFromString(text, 'text/html');
        else result.response = text;
      }
    }
    return result;
  };
  const tell = (details, name, value) => { if (typeof details[name] === 'function') try { details[name](value); } catch (e) { console.error(e); } };
  const finish = (id, name, m) => {
    const details = open.get(id);
    if (!details) return;
    open.delete(id);
    const result = answer(details, m);
    tell(details, 'onreadystatechange', result); tell(details, name, result); tell(details, 'onloadend', result);
  };
  const GM_xmlhttpRequest = details => {
    const id = ++count, headers = {};
    open.set(id, details);
    for (const k of Object.keys(details.headers || {})) headers[k] = String(details.headers[k]);
    const send = body => { if (open.has(id)) post({ id, url: new URL(details.url, location.href).href, method: String(details.method || 'GET').toUpperCase(), headers, body, timeout: +details.timeout || 0, anonymous: !!details.anonymous, user: details.user || '', password: details.password || '' }); };
    if (details.data === undefined || details.data === null) send();
    else {
      const wrapped = new Reply(details.data), type = wrapped.headers.get('content-type');
      if (type && !Object.keys(headers).some(k => /^content-type$/i.test(k))) headers['Content-Type'] = typeof details.data === 'string' ? 'application/x-www-form-urlencoded' : type;
      wrapped.arrayBuffer().then(b => send(textOf(new Uint8Array(b))), () => finish(id, 'onerror', { error: 'The data could not be read' }));
    }
    return { abort() { if (open.has(id)) { post({ abort: id }); finish(id, 'onabort', {}); } } };
  };
  if (channel) channel.onmessage = event => {
    const m = read(event.data);
    if (m.command) { const run = commands.get(m.command); if (run) run(); }
    else finish(m.id, m.error ? (m.late ? 'ontimeout' : 'onerror') : 'onload', m);
  };

  const GM_getValue = (key, other) => { const v = call('get', key); return v ? read(v) : other; };
  const GM_setValue = (key, value) => {
    const old = GM_getValue(key), text = write(value);
    if (text === undefined) return GM_deleteValue(key);
    call('set', key, text);
    for (const w of watchers.values()) if (w[0] === key) w[1](key, old, value, false);
  };
  const GM_deleteValue = key => { call('delete', key); };
  const GM_listValues = () => read(call('list'));
  const GM_addValueChangeListener = (key, run) => { watchers.set(++count, [key, run]); return count; };
  const GM_removeValueChangeListener = id => { watchers.delete(id); };
  const GM_addElement = (parent, tag, attributes) => {
    if (typeof parent === 'string') { attributes = tag; tag = parent; parent = null; }
    const e = document.createElement(tag);
    for (const [k, v] of Object.entries(attributes || {})) if (k === 'textContent' || k === 'innerHTML') e[k] = v; else e.setAttribute(k, v);
    (parent || (/^(script|link|style|meta)$/i.test(tag) ? document.head : document.body) || document.documentElement).append(e);
    return e;
  };
  const GM_addStyle = css => {
    const e = document.createElement('style'); e.textContent = css;
    const place = () => {
      (document.head || document.documentElement).append(e);
      if (!e.sheet || !e.sheet.cssRules.length && css.trim()) try { const s = new CSSStyleSheet(); s.replaceSync(css); document.adoptedStyleSheets = [...document.adoptedStyleSheets, s]; } catch (x) { }
    };
    if (document.documentElement) place(); else new MutationObserver((l, o) => { if (document.documentElement) { o.disconnect(); place(); } }).observe(document, { childList: true });
    return e;
  };
  const GM_openInTab = (url, options) => { post({ open: new URL(url, location.href).href, background: options === true || !!(options && options.active === false) }); return { close() { }, closed: false }; };
  const GM_setClipboard = text => post({ copy: String(text) });
  const GM_notification = (text, title) => post({ notice: typeof text === 'object' ? [text.title, text.text].filter(Boolean).join(': ') : (title ? title + ': ' : '') + text });
  const GM_download = (url, name) => { const d = typeof url === 'object' ? url : { url, name }; post({ download: new URL(d.url, location.href).href }); return { abort() { } }; };
  const GM_registerMenuCommand = (label, run) => { const id = ++count; commands.set(id, run); post({ menu: id, label: String(label) }); return id; };
  const GM_unregisterMenuCommand = id => { commands.delete(id); post({ unmenu: id }); };
  const GM_getResourceText = name => { const r = call('resource', name); return r ? new Decoder().decode(bytesOf(read(r)[1])) : null; };
  const GM_getResourceURL = name => { const r = call('resource', name); if (!r) return null; const [type, data] = read(r); return 'data:' + type + ';base64,' + data; };
  const GM_log = (...values) => console.log(...values);
  const GM_info = { script: META.script, scriptMetaStr: META.header, scriptHandler: 'DownShark', version: META.app, scriptWillUpdate: false };

  const every = { GM_xmlhttpRequest, GM_getValue, GM_setValue, GM_deleteValue, GM_listValues, GM_addValueChangeListener, GM_removeValueChangeListener, GM_addElement, GM_addStyle, GM_openInTab, GM_setClipboard, GM_notification, GM_download, GM_registerMenuCommand, GM_unregisterMenuCommand, GM_getResourceText, GM_getResourceURL, GM_log };
  const own = {}, GM = { info: GM_info };
  for (const name of META.grants) if (every[name]) own[name] = every[name];
  for (const [name, run] of Object.entries(own)) {
    const short = name === 'GM_xmlhttpRequest' ? 'xmlHttpRequest' : name === 'GM_getResourceURL' ? 'getResourceUrl' : name.slice(3);
    GM[short] = name !== 'GM_xmlhttpRequest' ? async (...values) => run(...values) : details => {
      let handle;
      const promise = new Promise((done, fail) => {
        const copy = Object.assign({}, details);
        copy.onload = r => { tell(details, 'onload', r); done(r); };
        for (const k of ['onerror', 'ontimeout', 'onabort']) copy[k] = r => { tell(details, k, r); fail(r); };
        handle = run(copy);
      });
      promise.abort = () => handle.abort();
      return promise;
    };
  }

  const start = () => script.call(window, GM, GM_info, window, ...Object.keys(every).map(n => own[n]));

  const loaded = run => document.readyState === 'loading' ? document.addEventListener('DOMContentLoaded', run, { once: true }) : run();
  if (META.runAt === 'document-start') start();
  else if (META.runAt === 'document-body') { if (document.body) start(); else new MutationObserver((l, o) => { if (document.body) { o.disconnect(); start(); } }).observe(document, { childList: true, subtree: true }); }
  else if (META.runAt === 'document-end') loaded(start);
  else loaded(() => setTimeout(start, 0));
})(function (GM, GM_info, unsafeWindow, GM_xmlhttpRequest, GM_getValue, GM_setValue, GM_deleteValue, GM_listValues, GM_addValueChangeListener, GM_removeValueChangeListener, GM_addElement, GM_addStyle, GM_openInTab, GM_setClipboard, GM_notification, GM_download, GM_registerMenuCommand, GM_unregisterMenuCommand, GM_getResourceText, GM_getResourceURL, GM_log) {
%CODE%
});
