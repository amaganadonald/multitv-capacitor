/* Aperçu dans un navigateur d'ordinateur : remplace les fenêtres natives par des iframes.
   Sur la télé, ce fichier ne fait rien. */
window.makeTiles = function () {
  var C = window.capacitorExports;
  if (C && C.Capacitor.isNativePlatform()) return C.registerPlugin('Tiles');

  document.documentElement.style.background = '#000';
  var boxes = {}, listeners = {};
  function box(o) {
    var b = boxes[o.id];
    if (!b) {
      b = boxes[o.id] = document.createElement('div');
      b.style.cssText = 'position:fixed;background:#000';
      document.body.prepend(b);
    }
    ['x', 'y', 'w', 'h'].forEach(function (k, i) {
      if (o[k] !== undefined) b.style[['left', 'top', 'width', 'height'][i]] = o[k] * 100 + '%';
    });
    return b;
  }
  var calls = (window.__calls = []);
  function log(name, fn) {
    return function (o) { calls.push([name, o]); return Promise.resolve(fn ? fn(o || {}) : undefined); };
  }
  return {
    info: log('info', function () { return { address: 'http://192.168.1.20:8088', pin: '4821', crashed: false }; }),
    open: log('open', function (o) {
      var e = document.createElement(o.kind === 'video' ? 'video' : 'iframe');
      e.style.cssText = 'width:100%;height:100%;border:0';
      if (o.kind === 'video') { e.autoplay = true; e.muted = true; }
      e.src = o.url;
      box(o).replaceChildren(e);
    }),
    bounds: log('bounds', box),
    order: log('order', function (o) { o.ids.forEach(function (id, i) { if (boxes[id]) boxes[id].style.zIndex = i - 10; }); }),
    close: log('close', function (o) { if (boxes[o.id]) { boxes[o.id].remove(); delete boxes[o.id]; } }),
    control: log('control'), security: log('security'), probe: log('probe', function () { return { video: true, previous: '' }; }),
    wipe: log('wipe', function () { Object.keys(boxes).forEach(function (id) { boxes[id].remove(); delete boxes[id]; }); }), sound: log('sound'), pointer: log('pointer'), exit: log('exit'), keyboard: log('keyboard'),
    addListener: function (n, f) { listeners[n] = f; },
    emit: function (n, d) { listeners[n](d); }
  };
};
