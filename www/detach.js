/* Mode « détaché » : injecté dans chaque page ET chaque iframe.
   Par défaut la page reste normale. Sur demande (incrustation), la vidéo remplit toute la
   fenêtre et le reste de la page disparaît derrière. Si la vidéo est dans une iframe, l'iframe est agrandie elle aussi. */
(function () {
  if (window.__mvReady) return;
  window.__mvReady = true;

  var on = false;           // mode détaché actif ?
  var target = null;        // élément agrandi (video ou iframe)
  var targetArea = 0;
  var saved = [];           // [élément, style d'origine]
  var frames = new Map();   // fenêtre enfant -> { playing, video }
  var suspended = [];
  var forcedMute = false;
  // Le lecteur YouTube intégré remplit déjà son cadre : on ne touche pas à ses commandes.
  var ownPlayer = /(^|\.)youtube(-nocookie)?\.com$/.test(location.hostname) && /^\/embed\//.test(location.pathname);

  var FILL = {
    position: 'fixed', top: '0', left: '0', right: 'auto', bottom: 'auto', width: '100vw', height: '100vh',
    'max-width': 'none', 'max-height': 'none', 'min-width': '0', 'min-height': '0', margin: '0', padding: '0',
    border: '0', transform: 'none', 'z-index': '2147483647', 'object-fit': 'contain', background: '#000',
    opacity: '1', visibility: 'visible', 'clip-path': 'none'
  };
  // Les parents ne doivent ni rogner, ni déplacer, ni recouvrir la vidéo.
  var PARENT = {
    transform: 'none', filter: 'none', perspective: 'none', contain: 'none', 'container-type': 'normal',
    'will-change': 'auto', 'clip-path': 'none', 'mask-image': 'none', 'backdrop-filter': 'none', overflow: 'visible',
    position: 'static', 'z-index': 'auto', isolation: 'auto', opacity: '1', 'content-visibility': 'visible'
  };

  function all(selector, root, out) {
    out = out || [];
    root = root || document;
    root.querySelectorAll(selector).forEach(function (e) { out.push(e); });
    root.querySelectorAll('*').forEach(function (e) { if (e.shadowRoot) all(selector, e.shadowRoot, out); });
    return out;
  }
  function area(e) { var r = e.getBoundingClientRect(); return r.width * r.height; }
  function playing(e) {
    if (e.tagName === 'VIDEO') return !e.paused && !e.ended && e.readyState > 1;
    var f = frames.get(e.contentWindow);
    return !!(f && f.playing);
  }
  function hasVideo(e) {
    if (e.tagName === 'VIDEO') return !!(e.currentSrc || e.src || e.srcObject || e.querySelector('source'));
    var f = frames.get(e.contentWindow);
    return !!(f && f.video);
  }
  function candidates(test) {
    return all('video').concat(all('iframe')).filter(function (e) { return test(e) && area(e) >= 160 * 90; });
  }
  function biggest(list) {
    return list.reduce(function (best, e) { return !best || area(e) > area(best) ? e : best; }, null);
  }
  function parentOf(e) { return e.parentElement || (e.getRootNode() && e.getRootNode().host) || null; }

  function style(e, rules) {
    if (!saved.some(function (s) { return s[0] === e; })) saved.push([e, e.getAttribute('style')]);
    for (var k in rules) {
      if (e.style.getPropertyPriority(k) !== 'important') e.style.setProperty(k, rules[k], 'important');
    }
  }
  function restore() {
    saved.forEach(function (s) {
      if (s[1] === null) s[0].removeAttribute('style'); else s[0].setAttribute('style', s[1]);
    });
    saved = [];
  }
  function apply() {
    if (!on || !target || ownPlayer) return;
    style(target, FILL);
    for (var p = parentOf(target); p && p !== document.documentElement; p = parentOf(p)) style(p, PARENT);
    style(document.documentElement, { overflow: 'hidden', background: '#000' });
  }

  function tick() {
    if (!document.documentElement) return;
    if (target && !target.isConnected) { restore(); target = null; }
    var next = biggest(candidates(function (e) { return e !== target && playing(e); }));
    // On ne change de vidéo que si l'actuelle est arrêtée (ex. publicité terminée).
    if (next && (!target || (!playing(target) && area(next) >= targetArea / 2))) {
      restore();
      target = next;
      targetArea = area(next);
    }
    apply();
    if (forcedMute) all('video,audio').forEach(function (m) { m.muted = true; });
    if (window.parent !== window) window.parent.postMessage({
      __mvChild: true, playing: !!target && playing(target), video: !!target || candidates(hasVideo).length > 0
    }, '*');
  }

  function command(c) {
    if (c === 'detach') {
      if (!on) {
        var pick = biggest(candidates(playing)) || biggest(candidates(hasVideo));
        if (pick) { restore(); target = pick; targetArea = area(pick); }
      }
      on = true;
      apply();
      if (target && target.tagName === 'VIDEO') {
        // Certains sites (YouTube) démarrent en muet.
        if (!forcedMute) target.muted = false;
        if (target.paused) play(target);
      }
      // Seule l'iframe qui contient la vidéo est concernée, pas les publicités voisines.
      if (target && target.tagName === 'IFRAME') target.contentWindow.postMessage({ __mv: c }, '*');
      return;
    }
    if (c === 'attach') { on = false; restore(); }
    else if (c === 'mute' || c === 'unmute') {
      forcedMute = c === 'mute';
      all('video,audio').forEach(function (m) { m.muted = forcedMute; });
    } else if (c === 'suspend') {
      suspended = all('video').filter(function (v) { return !v.paused; });
      suspended.forEach(function (v) { v.pause(); });
    } else if (c === 'resume') {
      suspended.forEach(play);
      suspended = [];
    } else {
      var v = target && target.tagName === 'VIDEO' ? target : target ? null : biggest(all('video'));
      if (v) {
        if (c === 'toggle') { if (v.paused) play(v); else v.pause(); }
        if (c === 'forward') v.currentTime += 10;
        if (c === 'rewind') v.currentTime -= 10;
      }
      // La vidéo est dans une iframe connue : on ne parle qu'à elle.
      if (target) { if (target.tagName === 'IFRAME') target.contentWindow.postMessage({ __mv: c }, '*'); return; }
    }
    all('iframe').forEach(function (f) { if (f.contentWindow) f.contentWindow.postMessage({ __mv: c }, '*'); });
  }
  function play(v) { var p = v.play(); if (p && p.catch) p.catch(function () {}); }

  window.addEventListener('message', function (e) {
    var d = e.data;
    if (!d || typeof d !== 'object') return;
    if (typeof d.__mv === 'string' && (e.source === window || e.source === window.parent)) {
      e.stopImmediatePropagation();
      command(d.__mv);
    } else if (d.__mvChild) {
      e.stopImmediatePropagation();
      var known = frames.has(e.source);
      frames.set(e.source, { playing: !!d.playing, video: !!d.video });
      // L'iframe de la vidéo s'est rechargée pendant l'incrustation.
      if (!known && on && target && target.contentWindow === e.source) e.source.postMessage({ __mv: 'detach' }, '*');
    }
  }, true);

  // Lu par l'application pour savoir si la page contient une vidéo.
  window.__mvHasVideo = function () { return !!target || candidates(hasVideo).length > 0; };

  // YouTube se met en pause quand sa fenêtre change de taille (agrandir, incrustation, barre).
  // Tant qu'une vidéo joue, sa page n'en est pas avertie : le CSS ci-dessous ajuste la vidéo à sa place.
  if (/(^|\.)youtube\.com$/.test(location.hostname) && !ownPlayer) {
    window.addEventListener('resize', function (e) {
      if (e.target === window && all('video').some(playing)) e.stopImmediatePropagation();
    }, true);
    var sheet = new CSSStyleSheet();
    sheet.replaceSync('#movie_player .html5-video-container{position:absolute!important;inset:0!important;width:100%!important;height:100%!important}' +
      '#movie_player video{left:0!important;top:0!important;width:100%!important;height:100%!important;object-fit:contain!important}');
    document.adoptedStyleSheets = document.adoptedStyleSheets.concat(sheet);
  }

  document.addEventListener('playing', function () { setTimeout(tick, 50); }, true);
  setInterval(tick, 1000);
})();
