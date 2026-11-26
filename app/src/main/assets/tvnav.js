/*
 * Hill Media navigation layer.
 * Injected into the web app on every page load so the Fire TV remote works:
 *  - D-pad moves a visible focus ring between clickable things (spatial navigation)
 *  - OK/Select clicks the focused item
 *  - Media keys control the playing video
 * The web app itself doesn't need any changes.
 */
(function () {
  if (window.__hillTV) return;
  window.__hillTV = true;

  // ---- Hand video streams to the native player ----
  // The app plays with hls.js (XHR) or <video src>. Report those URLs to the app;
  // the app decides if it's a stream and opens the native player.
  if (window.HillNative) {
    var report = function (u) {
      try { if (u && /^https?:/i.test(String(u))) window.HillNative.play(String(u)); } catch (e) {}
    };
    var xo = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function (m, u) { report(u); return xo.apply(this, arguments); };
    if (window.fetch) {
      var fo = window.fetch;
      window.fetch = function (input) {
        report(typeof input === 'string' ? input : (input && input.url));
        return fo.apply(this, arguments);
      };
    }
    var d = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
    if (d && d.set) {
      Object.defineProperty(HTMLMediaElement.prototype, 'src', {
        configurable: true, enumerable: d.enumerable, get: d.get,
        set: function (v) { report(v); return d.set.call(this, v); }
      });
    }
    var sa = Element.prototype.setAttribute;
    Element.prototype.setAttribute = function (n, v) {
      if (n === 'src' && (this.tagName === 'VIDEO' || this.tagName === 'SOURCE' || this.tagName === 'AUDIO')) report(v);
      return sa.apply(this, arguments);
    };
  }

  var SELECTOR = [
    'a[href]', 'button', 'input', 'select', 'textarea', 'video',
    '[role="button"]', '[role="link"]', '[role="tab"]', '[role="option"]',
    '[onclick]', '[tabindex]:not([tabindex="-1"])',
    '.channel', '.card', '.item', '.tile', 'li[data-id]', '[data-stream-id]'
  ].join(',');

  // Focus ring styling – big and obvious from the sofa.
  var style = document.createElement('style');
  style.textContent =
    '.rtv-focus{outline:4px solid var(--hm-acc,#55b2f2) !important;outline-offset:2px !important;' +
    'box-shadow:0 0 0 6px color-mix(in srgb,var(--hm-acc,#55b2f2) 35%,transparent) !important;border-radius:6px;' +
    'transform:scale(1.03);transition:transform .08s ease;position:relative;z-index:2}' +
    'html{cursor:none}';
  (document.head || document.documentElement).appendChild(style);

  var current = null;

  function visible(el) {
    if (!el || el.disabled) return false;
    var r = el.getBoundingClientRect();
    if (r.width < 4 || r.height < 4) return false;
    var cs = window.getComputedStyle(el);
    if (cs.visibility === 'hidden' || cs.display === 'none' || cs.opacity === '0') return false;
    return true;
  }

  // Favourite / star buttons: never the main focus target (Menu button toggles them instead).
  function isFav(el) {
    var s = ((el.className && el.className.baseVal !== undefined ? el.className.baseVal : el.className) || '') + ' ' +
            (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || '');
    if (/fav|star|heart/i.test(s)) return true;
    var t = (el.textContent || '').trim();
    return t.length <= 2 && /[★☆♥♡⭐]/.test(t);
  }

  function nearViewport(r) {
    var h = window.innerHeight, w = window.innerWidth;
    return r.bottom > -h && r.top < h * 2 && r.right > -w && r.left < w * 2;
  }

  // Anything the web app made clickable via JS shows a pointer cursor – treat those as targets too.
  function pointerTargets() {
    var out = [];
    var els = document.querySelectorAll('div,li,span,img,article,section,tr,td,p,figure,label');
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      var r = el.getBoundingClientRect();
      if (r.width < 4 || r.height < 4 || !nearViewport(r)) continue;
      if (window.getComputedStyle(el).cursor !== 'pointer') continue;
      // cursor is inherited: only keep the element where pointer *starts*
      var p = el.parentElement;
      if (p && window.getComputedStyle(p).cursor === 'pointer') continue;
      out.push(el);
    }
    return out;
  }

  function candidates() {
    var list = Array.prototype.slice.call(document.querySelectorAll(SELECTOR)).concat(pointerTargets());
    list = list.filter(function (el, i) { return list.indexOf(el) === i && !isFav(el) && visible(el); });
    // Prefer the outermost clickable element (a whole channel row, not an icon inside it).
    return list.filter(function (el) {
      var p = el.parentElement;
      while (p && p !== document.body) {
        if (list.indexOf(p) !== -1 && p.tagName !== 'VIDEO') {
          var pr = p.getBoundingClientRect();
          // ...unless the "parent" is a huge container like the whole list or page
          if (pr.height < window.innerHeight * 0.6 || pr.width < window.innerWidth * 0.6) return false;
        }
        p = p.parentElement;
      }
      return true;
    });
  }

  // Full pointer/mouse/click sequence so it works whatever event the app listens for.
  function press(el) {
    var r = el.getBoundingClientRect();
    var o = { bubbles: true, cancelable: true, view: window, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2 };
    try { el.dispatchEvent(new PointerEvent('pointerdown', o)); } catch (e) {}
    el.dispatchEvent(new MouseEvent('mousedown', o));
    try { el.dispatchEvent(new PointerEvent('pointerup', o)); } catch (e) {}
    el.dispatchEvent(new MouseEvent('mouseup', o));
    el.click();
  }

  function setFocus(el) {
    if (!el) return;
    if (current) current.classList.remove('rtv-focus');
    current = el;
    el.classList.add('rtv-focus');
    if (!el.hasAttribute('tabindex') && !/^(A|BUTTON|INPUT|SELECT|TEXTAREA)$/.test(el.tagName)) {
      el.setAttribute('tabindex', '-1');
    }
    try { el.focus({ preventScroll: true }); } catch (e) { el.focus(); }
    el.scrollIntoView({ block: 'nearest', inline: 'nearest', behavior: 'smooth' });
  }

  function zoneOf(el) { return el.closest && el.closest('nav') ? 'nav' : 'page'; }

  function center(r) { return { x: r.left + r.width / 2, y: r.top + r.height / 2 }; }

  function move(dir) {
    var list = candidates();
    if (!list.length) return false;
    if (!current || !document.contains(current) || !visible(current)) {
      setFocus(list[0]);
      return true;
    }
    var from = current.getBoundingClientRect();
    var c = center(from);
    var fromZone = zoneOf(current);
    var best = null, bestScore = Infinity;
    list.forEach(function (el) {
      if (el === current) return;
      var r = el.getBoundingClientRect();
      var t = center(r);
      var dx = t.x - c.x, dy = t.y - c.y;
      // Measure from edge to edge, not centre to centre, so a narrow box sitting to the
      // right of a row (e.g. a drop-down next to its label) isn't skipped for something further away.
      var gapX = Math.max(0, r.left - from.right, from.left - r.right);
      var gapY = Math.max(0, r.top - from.bottom, from.top - r.bottom);
      var primary, cross;
      if (dir === 'left')  { if (r.right > from.left + 1) return; primary = from.left - r.right; cross = gapY; }
      if (dir === 'right') { if (r.left < from.right - 1) return; primary = r.left - from.right; cross = gapY; }
      if (dir === 'up')    { if (r.bottom > from.top + 1) return; primary = from.top - r.bottom; cross = gapX; }
      if (dir === 'down')  { if (r.top < from.bottom - 1) return; primary = r.top - from.bottom; cross = gapX; }
      // Tie-break on centre distance so the most aligned of several overlapping targets wins.
      var score = Math.max(0, primary) + cross * 2.5 + (dir === 'up' || dir === 'down' ? Math.abs(dx) : Math.abs(dy)) * 0.05;
      // Up/down never jump between the side menu and the page; Left/Right do that.
      if ((dir === 'up' || dir === 'down') && zoneOf(el) !== fromZone) return;
      if (score < bestScore) { bestScore = score; best = el; }
    });
    if (best) { setFocus(best); return true; }
    return false;
  }

  function activeVideo() {
    var vids = document.querySelectorAll('video');
    for (var i = 0; i < vids.length; i++) if (visible(vids[i])) return vids[i];
    return vids[0] || null;
  }

  function isTyping(el) {
    return el && (el.tagName === 'TEXTAREA' ||
      (el.tagName === 'INPUT' && !/^(button|submit|checkbox|radio|range)$/i.test(el.type)));
  }

  document.addEventListener('keydown', function (e) {
    var k = e.key;
    var active = document.activeElement;

    // While typing in a text box let left/right move the cursor; up/down leave the box.
    if (isTyping(active) && (k === 'ArrowLeft' || k === 'ArrowRight')) return;

    var dirs = { ArrowLeft: 'left', ArrowRight: 'right', ArrowUp: 'up', ArrowDown: 'down' };
    if (dirs[k]) {
      // Full-screen video with nothing else to move to: left/right seek 10s.
      var v = activeVideo();
      if (v && document.fullscreenElement && (k === 'ArrowLeft' || k === 'ArrowRight')) {
        v.currentTime = Math.max(0, v.currentTime + (k === 'ArrowRight' ? 10 : -10));
        e.preventDefault();
        return;
      }
      if (move(dirs[k])) e.preventDefault();
      return;
    }

    if (k === 'Enter' && current && document.contains(current)) {
      if (current.tagName === 'VIDEO') {
        current.paused ? current.play() : current.pause();
        e.preventDefault();
      } else if (!isTyping(current) && current.tagName !== 'SELECT') {
        press(current);
        e.preventDefault();
      }
    }
  }, true);

  // Keep the ring in sync if the page moves focus itself (e.g. after login).
  document.addEventListener('focusin', function (e) {
    if (e.target && e.target !== current && e.target.matches && e.target.matches(SELECTOR)) {
      if (current) current.classList.remove('rtv-focus');
      current = e.target;
      current.classList.add('rtv-focus');
    }
  });

  // Called from the Android side for remote media buttons.
  window.__hmMedia = function (action) {
    var v = activeVideo();
    if (!v) return false;
    if (action === 'playpause') v.paused ? v.play() : v.pause();
    if (action === 'play') v.play();
    if (action === 'pause') v.pause();
    if (action === 'ff') v.currentTime += 30;
    if (action === 'rw') v.currentTime = Math.max(0, v.currentTime - 30);
    return true;
  };

  // Called from the Android side for the Menu (☰) button: toggle favourite on the focused row.
  window.__hmFav = function () {
    if (!current) return false;
    var scope = current;
    for (var depth = 0; scope && depth < 4; depth++, scope = scope.parentElement) {
      // Only real buttons: the yellow star icon on a favourite row would otherwise be "pressed"
      // instead, which plays the channel rather than removing it.
      var all = scope.querySelectorAll('button, [role="button"]');
      for (var i = 0; i < all.length; i++) {
        if (all[i] !== current && isFav(all[i]) && visible(all[i])) {
          var lbl = (all[i].getAttribute('aria-label') || all[i].getAttribute('title') || '');
          press(all[i]);
          toast(/remove/i.test(lbl) ? 'Removed from favourites' : '★ Added to favourites');
          return true;
        }
      }
    }
    return false;
  };

  var toastEl = null, toastT = null;
  function toast(msg) {
    if (!toastEl) {
      toastEl = document.createElement('div');
      toastEl.style.cssText = 'position:fixed;left:50%;bottom:48px;transform:translateX(-50%);z-index:2000;' +
        'padding:12px 22px;border-radius:99px;font:600 18px sans-serif;color:#000;' +
        'background:var(--hm-acc,#55b2f2);box-shadow:0 10px 30px rgba(0,0,0,.5);pointer-events:none';
      document.body.appendChild(toastEl);
    }
    toastEl.textContent = msg;
    toastEl.style.display = 'block';
    clearTimeout(toastT);
    toastT = setTimeout(function () { toastEl.style.display = 'none'; }, 1800);
  }

  // Called from the Android side for the Back button. Returns true if handled here.
  window.__hmBack = function () {
    if (document.fullscreenElement) { document.exitFullscreen(); return true; }
    // Let the web app close any open modal/player with Escape.
    var ev = new KeyboardEvent('keydown', { key: 'Escape', keyCode: 27, bubbles: true, cancelable: true });
    var notCancelled = (document.activeElement || document.body).dispatchEvent(ev);
    return !notCancelled; // app called preventDefault => it handled Escape
  };

  // Give the first item focus once the page has drawn.
  setTimeout(function () { if (!current) move('down'); }, 600);
  // Buttons the web app marks with data-tv-autofocus (e.g. Play on a film or series page)
  // get the focus as soon as they appear.
  var autoSeen = typeof WeakSet !== 'undefined' ? new WeakSet() : null;
  function checkAutofocus() {
    var els = document.querySelectorAll('[data-tv-autofocus]');
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      if (autoSeen && autoSeen.has(el)) continue;
      if (!visible(el)) continue;
      if (autoSeen) autoSeen.add(el);
      setFocus(el);
      return true;
    }
    return false;
  }

  var pending = null;
  new MutationObserver(function () {
    if (pending) return;
    pending = setTimeout(function () {
      pending = null;
      if (checkAutofocus()) return;
      if (!current || !document.contains(current) || !visible(current)) { current = null; move('down'); }
    }, 150);
  }).observe(document.documentElement, { childList: true, subtree: true });
})();
