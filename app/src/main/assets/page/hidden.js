(function () {
  if (window !== window.top) return;
  const all = %RULES%, own = all[location.hostname.toLowerCase()];
  if (!own) return;
  const sheet = new CSSStyleSheet();
  for (const s of own) try { sheet.insertRule(s + '{display:none!important}', sheet.cssRules.length); } catch (e) { }
  const attach = () => { if (!document.adoptedStyleSheets.includes(sheet)) document.adoptedStyleSheets = [...document.adoptedStyleSheets, sheet]; };
  attach();
  document.addEventListener('DOMContentLoaded', attach);
  addEventListener('load', attach);
})();
