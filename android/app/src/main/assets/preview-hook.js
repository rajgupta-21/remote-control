(function () {
  if (window.__rcHooked) return;
  window.__rcHooked = true;
  var post = function (o) { try { if (window.rcBridge) rcBridge.postMessage(JSON.stringify(o)); } catch (e) {} };
  var safe = function (a) {
    if (a instanceof Error) return a.message;
    if (typeof a === 'object' && a !== null) { try { return JSON.parse(JSON.stringify(a)); } catch (e) { return String(a); } }
    return a;
  };
  ['log', 'info', 'warn', 'error', 'debug'].forEach(function (level) {
    var orig = console[level];
    console[level] = function () {
      var args = Array.prototype.slice.call(arguments);
      var err = args.filter(function (a) { return a instanceof Error; })[0];
      post({ type: 'console', level: level, args: args.map(safe), stack: err ? err.stack : (level === 'error' ? new Error().stack.split('\n').slice(2).join('\n') : '') });
      return orig.apply(console, arguments);
    };
  });
  window.addEventListener('error', function (e) {
    post({ type: 'console', level: 'error', args: [e.message], stack: e.error && e.error.stack, source: e.filename, line: e.lineno });
  });
  window.addEventListener('unhandledrejection', function (e) {
    var r = e.reason;
    post({ type: 'console', level: 'error', args: ['Unhandled rejection: ' + (r && r.message ? r.message : String(r))], stack: r && r.stack });
  });

  // device width: Tablet/Desktop set a wider layout viewport
  var w = null;
  try { w = localStorage.getItem('__rcWidth'); } catch (e) {}
  if (w) document.addEventListener('DOMContentLoaded', function () {
    var m = document.querySelector('meta[name=viewport]');
    if (!m) { m = document.createElement('meta'); m.name = 'viewport'; document.head.appendChild(m); }
    m.content = 'width=' + w;
  });

  // inspect mode: tap an element to describe it
  var box = null, on = false;
  var selector = function (el) {
    var parts = [];
    while (el && el.nodeType === 1 && parts.length < 5) {
      var p = el.tagName.toLowerCase();
      if (el.id) { parts.unshift(p + '#' + el.id); break; }
      if (el.classList.length) p += '.' + Array.prototype.slice.call(el.classList, 0, 2).join('.');
      parts.unshift(p);
      el = el.parentElement;
    }
    return parts.join(' > ');
  };
  var onTap = function (e) {
    e.preventDefault(); e.stopPropagation();
    var el = e.target, r = el.getBoundingClientRect(), cs = getComputedStyle(el), styles = {};
    ['display', 'position', 'color', 'background-color', 'font-size', 'margin', 'padding'].forEach(function (k) { styles[k] = cs.getPropertyValue(k); });
    if (!box) { box = document.createElement('div'); box.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483647;border:2px solid #5B8CFF;background:rgba(91,140,255,.15)'; document.body.appendChild(box); }
    box.style.left = r.left + 'px'; box.style.top = r.top + 'px'; box.style.width = r.width + 'px'; box.style.height = r.height + 'px';
    post({ type: 'inspect', selector: selector(el), w: Math.round(r.width), h: Math.round(r.height), html: el.outerHTML.slice(0, 2048), styles: styles });
  };
  window.__rcInspect = function (v) {
    if (v === on) return; on = v;
    if (on) document.addEventListener('click', onTap, true);
    else { document.removeEventListener('click', onTap, true); if (box) { box.remove(); box = null; } }
  };
})();
