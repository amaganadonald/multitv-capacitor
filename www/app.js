'use strict';
const Tiles = window.makeTiles();
window.Tiles = Tiles; // pratique pour déboguer
const $ = (id) => document.getElementById(id);
const HOME = 'https://www.google.com/';
const MAX = 6;
const MIN = 0.12;

// ------------------------------------------------------------------ dispositions
// Position et taille en fraction de l'écran : [x, y, largeur, hauteur]
function grid(n) {
  const cols = Math.ceil(Math.sqrt(n)), rows = Math.ceil(n / cols);
  return Array.from({ length: n }, (_, i) => {
    const row = Math.floor(i / cols);
    const inRow = row === rows - 1 ? n - cols * row : cols; // la dernière ligne occupe toute la largeur
    return [(i % cols) / inRow, row / rows, 1 / inRow, 1 / rows];
  });
}
function oneBig(n) {
  const h = 1 / Math.max(n - 1, 3);
  return Array.from({ length: n }, (_, i) => (i ? [.75, (i - 1) * h, .25, h] : [0, 0, .75, 1]));
}
function layoutsFor(n) {
  return n === 1
    ? { 'Plein écran': grid(1) }
    : { 'Grille': grid(n), '1 grand + petits': oneBig(n) };
}

// ------------------------------------------------------------------ état
// Navigation privée : on ne garde que les réglages, jamais les adresses visitées.
const store = {
  get(k, d) { try { return JSON.parse(localStorage.getItem(k)) ?? d; } catch { return d; } },
  set(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch { /* stockage plein */ } }
};
['slots', 'order', 'recent', 'sound'].forEach((k) => localStorage.removeItem(k)); // ancienne version

const box = ([x, y, w, h]) => ({ x, y, w, h });
let config = store.get('config', null);
if (!config || !(config.count >= 1 && config.count <= MAX) || !layoutsFor(config.count)[config.layout]) {
  config = { count: 1, layout: 'Plein écran', boxes: null };
}
/* Un « slot » est un encart, ou une vidéo en incrustation (float).
   { id, x, y, w, h, title, alone (vidéo seule), float, homeId (encart d'origine) } */
let blockHttp = store.get('blockHttp', true) !== false;
let slots = [];
let nextId = 1;
let selId = '';
let soundId = '';
let zoomId = '';      // fenêtre agrandie à tout l'écran
let zoomBefore = null;
let editBefore = null;
let mode = 'admin';   // admin | select | pointer | menu | address | move | resize
let idleTimer = 0;
let hintTimer = 0;

const byId = (id) => slots.find((s) => s.id === id);
const cur = () => byId(selId);
const encarts = () => slots.filter((s) => !s.float);
const geo = ({ id, x, y, w, h }) => ({ id, x, y, w, h });
const place = (s) => Tiles.bounds(geo(s));
const label = (s) => (s.float ? 'Incrustation' : `Encart ${encarts().indexOf(s) + 1}`);

function save() {
  if (slots.length) {
    config.boxes = encarts().map((s) => { const g = s.id === zoomId ? zoomBefore : s; return [g.x, g.y, g.w, g.h]; });
  }
  store.set('config', config);
}
// Les incrustations restent toujours au-dessus des pages, comme dans Firefox.
function applyOrder() {
  slots.sort((a, b) => !!a.float - !!b.float);
  const rank = (s) => (s.float ? 2 : 0) + (s.id === zoomId || s.id === selId ? 1 : 0);
  return Tiles.order({ ids: [...slots].sort((a, b) => rank(a) - rank(b)).map((s) => s.id) });
}
function applySound() {
  if (!byId(soundId)) soundId = slots.length ? (cur() || slots[0]).id : '';
  return Tiles.sound(soundId ? { id: soundId } : {});
}

// ------------------------------------------------------------------ navigation
/* Une adresse est ouverte telle quelle ; tout le reste devient une recherche Google. */
function resolveInput(raw) {
  const text = raw.trim();
  if (!text) return null;
  const hasScheme = /^https?:\/\//i.test(text);
  if (hasScheme || (!/\s/.test(text) && /^[^/?#]+\.[a-z]{2,}(:\d+)?([/?#]|$)/i.test(text))) {
    try {
      const u = new URL(hasScheme ? text : 'https://' + text);
      // « : » = page d'un wiki (File:film.webm), pas le fichier lui-même.
      return { url: u.href, kind: /^[^:]+\.(mp4|m4v|webm|mov|mkv|m3u8|ogv)$/i.test(u.pathname) ? 'video' : 'page' };
    } catch { /* pas une adresse : on cherche */ }
  }
  return { url: HOME + 'search?q=' + encodeURIComponent(text), kind: 'page' };
}
async function openIn(s, link) {
  s.alone = false;
  s.title = '';
  try {
    await Tiles.open({ ...geo(s), ...link });
    applyOrder();
    applySound();
  } catch (e) { hint('Ouverture impossible : ' + e.message, 6000); }
}
const openHome = (s) => openIn(s, { url: HOME, kind: 'page' });
function newSlot(b) { return { id: String(nextId++), ...b, title: '' }; }
function remove(s) {
  if (s.id === zoomId) unzoom();
  Tiles.close({ id: s.id });
  slots = slots.filter((o) => o !== s);
  if (selId === s.id && slots.length) selId = slots[0].id;
  applySound();
}

/* Applique la page admin : garde les encarts déjà ouverts, ajoute ou ferme les autres. */
async function start() {
  unzoom();
  const boxes = config.boxes && config.boxes.length === config.count ? config.boxes : layoutsFor(config.count)[config.layout];
  encarts().slice(config.count).forEach(remove);
  encarts().forEach((s, i) => { Object.assign(s, box(boxes[i])); place(s); });
  const added = boxes.slice(encarts().length).map((b) => newSlot(box(b)));
  slots.push(...added);
  if (!cur()) selId = slots[0].id;
  save();
  setMode('select');
  await Promise.all(added.map(openHome));
  if (added.length && mode === 'select') { selId = added[0].id; navigate(); }
}

/* Incrustation, comme dans Firefox : la vidéo sort de la page et flotte au-dessus de tout,
   pendant que l'encart revient à la page précédente et reste utilisable. */
async function incrust() {
  const s = cur();
  const info = await Tiles.probe({ id: s.id });
  if (!info.video) { hint('Aucune vidéo trouvée : lancez d\u2019abord la vidéo dans la page', 5000); return; }
  unzoom();
  await stopPointer();
  const n = slots.filter((o) => o.float).length;
  const replacement = newSlot(box([s.x, s.y, s.w, s.h]));
  slots.splice(slots.indexOf(s), 1, replacement, s);
  Object.assign(s, { float: true, alone: true, homeId: replacement.id }, box([.64 - (n % 3) * .32, n >= 3 ? .04 : .63, .33, .33]));
  Tiles.control({ id: s.id, action: 'detach' });
  place(s);
  soundId = s.id;
  setMode('select');
  await openIn(replacement, { url: info.previous || HOME, kind: 'page' });
  hint('Vidéo en incrustation · choisissez-la puis OK pour la déplacer ou l\u2019agrandir', 6000);
}
function backToEncart(s) {
  unzoom();
  const home = byId(s.homeId);
  if (home) {
    Object.assign(s, box([home.x, home.y, home.w, home.h]));
    slots = slots.filter((o) => o !== s);
    slots[slots.indexOf(home)] = s;
    Tiles.close({ id: home.id });
  }
  s.float = s.alone = false;
  slots.forEach((o) => { if (o.homeId === s.homeId) o.homeId = s.id; });
  Tiles.control({ id: s.id, action: 'attach' });
  place(s);
  applyOrder();
  applySound();
  setMode('select');
}
async function videoAlone(s) {
  const info = await Tiles.probe({ id: s.id });
  setMode('select');
  if (!info.video) { hint('Aucune vidéo trouvée : lancez d\u2019abord la vidéo dans la page', 5000); return; }
  s.alone = true;
  Tiles.control({ id: s.id, action: 'detach' });
}
function showPage(s) {
  s.alone = false;
  Tiles.control({ id: s.id, action: 'attach' });
}

// ------------------------------------------------------------------ agrandir
function zoom() {
  const s = cur();
  unzoom();
  zoomBefore = geo(s);
  zoomId = s.id;
  Object.assign(s, box([0, 0, 1, 1]));
  place(s);
  applyOrder();
  render();
  if (mode === 'select') hint('OK : menu · Retour : réduire', 4000);
}
function unzoom() {
  const s = byId(zoomId);
  if (s) { Object.assign(s, zoomBefore); place(s); }
  zoomId = '';
  zoomBefore = null;
  if (s) { applyOrder(); render(); }
}

// ------------------------------------------------------------------ affichage
function render() {
  const editing = mode === 'move' || mode === 'resize';
  $('slots').hidden = mode === 'admin';
  $('slots').replaceChildren(...slots.map((s) => {
    const d = document.createElement('div');
    const chosen = s.id === selId;
    d.className = 'slot' + (chosen ? ' sel' : '') + (chosen && editing ? ' edit' : '');
    d.style.cssText = `left:${s.x * 100}%;top:${s.y * 100}%;width:${s.w * 100}%;height:${s.h * 100}%;z-index:${(s.float ? 2 : 0) + (chosen ? 1 : 0)}`;
    d.hidden = mode === 'pointer' ? !chosen : !!zoomId && s.id !== zoomId && !s.float;
    if (mode !== 'pointer') {
      const tag = document.createElement('span');
      tag.className = 'tag';
      tag.textContent = `${label(s)}${s.title ? ' · ' + s.title : ''}${soundId === s.id ? ' · son' : ''}`;
      d.append(tag);
    }
    d.onclick = () => { if (mode === 'select') { select(s.id); if (s.alone) slotMenu(); else navigate(); } }; // souris
    return d;
  }));
}
function select(id) { selId = id; if (!zoomId) applyOrder(); render(); }
function hint(text, ms) {
  clearTimeout(hintTimer);
  $('hint').textContent = text;
  $('hint').hidden = !text;
  if (ms) hintTimer = setTimeout(() => { $('hint').hidden = true; }, ms);
}
function wake() {
  const was = document.body.classList.contains('idle');
  document.body.classList.remove('idle');
  clearTimeout(idleTimer);
  idleTimer = setTimeout(() => {
    if (mode === 'select' || mode === 'pointer') document.body.classList.add('idle');
  }, 4000);
  return was;
}
function setMode(m) {
  mode = m;
  for (const id of ['admin', 'menu', 'address']) $(id).hidden = m !== id;
  if (document.activeElement) document.activeElement.blur();
  if (m === 'select') hint(zoomId ? 'OK : menu · Retour : réduire' : 'Flèches : choisir · OK : menu · Retour : page admin', 4000);
  render();
  wake();
}
function button(text, run, on) {
  const b = document.createElement('button');
  b.textContent = text;
  b.onclick = run;
  if (on) b.className = 'on';
  return b;
}

// ------------------------------------------------------------------ page admin
function showAdmin() {
  setMode('admin');
  hint('');
  drawAdmin();
  $('actions').firstChild.focus();
  Tiles.info().then((n) => {
    document.querySelectorAll('.phone-address').forEach((e) => { e.textContent = n.address || 'réseau introuvable'; });
    document.querySelectorAll('.phone-pin').forEach((e) => { e.textContent = n.pin; });
  });
}
function drawAdmin() {
  $('counts').replaceChildren(...Array.from({ length: MAX }, (_, i) => i + 1).map((n) => button(String(n), () => {
    if (n !== config.count) config = { count: n, layout: Object.keys(layoutsFor(n))[0], boxes: null };
    drawAdmin();
    $('counts').children[n - 1].focus();
  }, n === config.count)));
  const layouts = Object.entries(layoutsFor(config.count));
  $('layouts').replaceChildren(...layouts.map(([name, boxes], i) => {
    const b = button(name, () => {
      config = { ...config, layout: name, boxes: null };
      drawAdmin();
      $('layouts').children[i].focus();
    }, name === config.layout);
    const mini = document.createElement('span');
    mini.className = 'mini';
    boxes.forEach(([x, y, w, h]) => {
      const m = document.createElement('i');
      m.style.cssText = `left:${x * 100}%;top:${y * 100}%;width:${w * 100}%;height:${h * 100}%`;
      mini.append(m);
    });
    b.prepend(mini);
    return b;
  }));
  $('security').replaceChildren(button(`Bloquer les sites non sécurisés (http) : ${blockHttp ? 'oui' : 'non'}`, async () => {
    blockHttp = !blockHttp;
    store.set('blockHttp', blockHttp);
    await Tiles.security({ blockHttp });
    drawAdmin();
    $('security').firstChild.focus();
  }, blockHttp));
  const actions = [button(slots.length ? 'Appliquer' : 'Démarrer', start)];
  if (slots.length) actions.push(button('Tout fermer et effacer la navigation', async () => {
    slots = [];
    selId = soundId = zoomId = '';
    await Tiles.wipe();
    showAdmin();
    hint('Encarts fermés, navigation effacée', 4000);
  }));
  actions.push(button('Quitter', () => Tiles.exit()));
  $('actions').replaceChildren(...actions);
}

// ------------------------------------------------------------------ menus
function showMenu(title, items) {
  setMode('menu');
  hint('');
  $('menu-title').textContent = title;
  $('menu-items').replaceChildren(...items.map(([text, run]) => button(text, run)));
  $('menu-items').firstChild.focus();
  $('menu').scrollTop = 0;
}
function slotMenu() {
  const s = cur(), id = s.id;
  const then = (run) => () => { setMode('select'); run(); };
  const ctl = (action) => () => Tiles.control({ id, action });
  const video = [
    ['Lecture / Pause', ctl('toggle')],
    ['Avancer de 10 s', ctl('forward')],
    ['Reculer de 10 s', ctl('rewind')]
  ];
  const size = zoomId === id ? ['Réduire', then(unzoom)] : ['Agrandir', then(zoom)];
  const items = [];
  if (s.float) items.push(...video, size, ['Remettre dans l\u2019encart', () => backToEncart(s)]);
  else if (s.alone) items.push(...video, size, ['Revenir à la page', () => { showPage(s); navigate(); }], ['Incrustation vidéo', incrust]);
  else {
    items.push(['Naviguer dans la page', navigate], ['Incrustation vidéo', incrust], size,
      ['Vidéo seule dans l\u2019encart', () => videoAlone(s)], ...video);
  }
  if (soundId !== id) items.push(['Mettre le son ici', then(() => { soundId = id; applySound(); render(); })]);
  if (!zoomId) items.push(['Déplacer', () => startEdit('move')], ['Changer la taille', () => startEdit('resize')]);
  if (!s.float) {
    items.push(['Rechercher ou saisir une adresse', showAddress], ['Accueil Google', async () => { await openHome(s); navigate(); }],
      ['Recharger', then(ctl('reload'))]);
  } else items.push(['Fermer l\u2019incrustation', then(() => { remove(s); render(); })]);
  items.push(['Page admin', showAdmin]);
  showMenu(label(s) + (s.title ? ' · ' + s.title : ''), items);
}
function showAddress() {
  setMode('address');
  hint('');
  $('address-title').textContent = label(cur());
  $('url').value = '';
  $('url').focus();
}
async function submit(text) {
  const link = resolveInput(text);
  if (!link) return;
  setMode('select');
  await openIn(cur(), link);
  navigate();
}
$('address-open').onclick = () => submit($('url').value);

// ------------------------------------------------------------------ pointeur, déplacement, taille
async function navigate() {
  setMode('pointer');
  applyOrder();
  await Tiles.pointer({ id: selId });
  hint('Flèches : pointeur · OK : cliquer · OK long : menu · Retour : page précédente', 5000);
}
const stopPointer = () => Tiles.pointer({});
function startEdit(m) {
  editBefore = geo(cur());
  setMode(m);
  hint(m === 'move'
    ? 'Flèches : déplacer · OK : valider · Retour : annuler'
    : 'Droite/Gauche : agrandir ou réduire · Haut/Bas : hauteur seule · OK : valider · Retour : annuler');
}
function edit(key, repeat) {
  const s = cur(), step = repeat ? .02 : .01;
  const dx = key === 'ArrowRight' ? step : key === 'ArrowLeft' ? -step : 0;
  const dy = key === 'ArrowDown' ? step : key === 'ArrowUp' ? -step : 0;
  const clamp = (v, a, b) => Math.min(Math.max(v, a), b);
  if (mode === 'move') {
    s.x += dx;
    s.y += dy;
  } else if (dx) {
    // Garde les proportions de la fenêtre.
    const f = clamp((s.w + dx) / s.w, Math.max(MIN / s.w, MIN / s.h), Math.min(1 / s.w, 1 / s.h));
    s.w *= f; s.h *= f;
  } else s.h = clamp(s.h + dy, MIN, 1);
  // Contre un bord, la fenêtre grandit vers l'intérieur.
  s.x = clamp(s.x, 0, 1 - s.w);
  s.y = clamp(s.y, 0, 1 - s.h);
  place(s);
  render();
}

// ------------------------------------------------------------------ télécommande
function moveSelection(key) {
  const c = (s) => [s.x + s.w / 2, s.y + s.h / 2];
  const [cx, cy] = c(cur());
  let best = null, score = Infinity;
  slots.forEach((s) => {
    if (s.id === selId) return;
    const [x, y] = c(s), dx = x - cx, dy = y - cy;
    const along = { ArrowRight: dx, ArrowLeft: -dx, ArrowDown: dy, ArrowUp: -dy }[key];
    const across = Math.abs(key === 'ArrowRight' || key === 'ArrowLeft' ? dy : dx);
    if (along > .01 && along + across * 2 < score) { score = along + across * 2; best = s; }
  });
  if (best) select(best.id);
}
function moveFocus(root, delta) {
  const list = [...root.querySelectorAll('input,button')];
  const at = list.indexOf(document.activeElement);
  const next = list[at < 0 ? 0 : (at + delta + list.length) % list.length];
  next.focus();
  next.scrollIntoView({ block: 'nearest' });
}
/* Page admin : Gauche/Droite dans la ligne, Haut/Bas d'une ligne à l'autre. */
function moveAdmin(key) {
  const at = document.activeElement.closest('.row') || $('actions');
  if (key === 'ArrowLeft' || key === 'ArrowRight') { moveFocus(at, key === 'ArrowRight' ? 1 : -1); return; }
  const rows = ['counts', 'layouts', 'security', 'actions'].map($);
  const next = rows[rows.indexOf(at) + (key === 'ArrowDown' ? 1 : -1)];
  if (next) (next.querySelector('.on') || next.firstChild).focus();
}
document.addEventListener('keydown', (e) => {
  const arrow = e.key.startsWith('Arrow'), ok = e.key === 'Enter';
  if (e.key === 'Escape') { e.preventDefault(); back(); return; } // clavier d'ordinateur
  if (!arrow && !ok) return;
  const typing = document.activeElement === $('url');
  if (typing && (e.key === 'ArrowLeft' || e.key === 'ArrowRight')) return;
  const wasIdle = wake();

  if (mode === 'admin' || mode === 'menu' || mode === 'address') {
    if (arrow) {
      e.preventDefault();
      if (mode === 'admin') moveAdmin(e.key);
      else if (e.key === 'ArrowDown') moveFocus($(mode), 1);
      else if (e.key === 'ArrowUp') moveFocus($(mode), -1);
    } else if (typing) {
      e.preventDefault();
      if ($('url').value.trim()) submit($('url').value); else Tiles.keyboard();
    } else if (e.repeat) e.preventDefault();
    return; // OK sur un bouton : clic normal
  }
  e.preventDefault();
  if (mode === 'move' || mode === 'resize') {
    if (arrow) edit(e.key, e.repeat);
    else if (!e.repeat) { setMode('select'); save(); }
    return;
  }
  if (mode !== 'select' || wasIdle) return; // la première touche réveille seulement l'affichage
  if (arrow) { if (!zoomId) moveSelection(e.key); } else if (!e.repeat) slotMenu();
});
let lastBack = 0;
function back() {
  if (mode === 'move' || mode === 'resize') { Object.assign(cur(), editBefore); place(cur()); setMode('select'); return; }
  if (mode === 'menu' || mode === 'address') { setMode('select'); return; }
  if (mode === 'select') { if (zoomId) { unzoom(); setMode('select'); } else showAdmin(); return; }
  if (mode !== 'admin') return;
  if (Date.now() - lastBack < 3000) { Tiles.exit(); return; }
  lastBack = Date.now();
  hint('Appuyez encore sur Retour pour quitter', 3000);
}

Tiles.addListener('key', async ({ key }) => {
  if (key === 'back') { back(); return; }
  if (!cur()) return;
  if (key === 'playpause') Tiles.control({ id: selId, action: 'toggle' });
  if (mode !== 'pointer') return;
  if (key === 'pointerEnd') setMode('select');
  if (key === 'incrust') incrust();
  if (key === 'zoom') { if (zoomId) unzoom(); else zoom(); }
  if (key === 'home') openHome(cur());
  if (key === 'menu') { await stopPointer(); slotMenu(); }
});
Tiles.addListener('state', ({ id, state, text }) => {
  const s = byId(id);
  if (!s) return;
  if (state === 'error') { wake(); hint(`${label(s)} : ${text}`, 7000); return; }
  s.title = text && !/^(https?:|about:|data:)/.test(text) ? text.slice(0, 60) : '';
  render();
});
Tiles.addListener('link', async ({ url }) => {
  const link = resolveInput(url);
  if (!link) return;
  if (!slots.length) await start();
  if (mode === 'pointer') await stopPointer();
  if (cur().float) selId = encarts()[0].id;
  setMode('select');
  await openIn(cur(), link);
  navigate();
});

// ------------------------------------------------------------------ démarrage
(async () => {
  await Tiles.security({ blockHttp });
  const n = await Tiles.info();
  showAdmin();
  if (n.crashed) hint('Trop lourd pour l\u2019appareil : choisissez moins d\u2019encarts.', 10000);
})();
