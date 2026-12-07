/*
 * Read-only offline access (issue #451). Registered by `src/offline/offline.ts` only once the
 * visitor is signed in, so an anonymous visit never installs it.
 *
 * What it does, and nothing more:
 *  - On install: keeps the app document and the entry assets it names, so the very next offline
 *    launch can start the app.
 *  - App-route navigations: network first; offline, the last document it kept.
 *  - Hashed `/assets/*`: kept as they are fetched (content-hashed, so never stale), dropped when a
 *    new build's document arrives.
 *  - A short allow-list of signed-in reads (SNAPSHOT_PATHS): network first; offline, the last copy,
 *    stamped with SNAPSHOT_HEADER (when it was taken, epoch ms) so the app can say how old it is.
 *  - Everything else, every write included, is not intercepted.
 *
 * The kept reads are plaintext task content outside the server's encryption, so everything is
 * wiped on any sign of the session ending: a 401, `/api/auth/me` answering signed-out, a sign-out
 * (seen here, and done again by the page, which also unregisters this worker).
 *
 * A worker's globals don't survive the browser stopping it, so "still signed in" is read from the
 * caches themselves: the data cache exists only from install or a signed-in `/me` until a wipe,
 * and the shell cache only while the data cache does (or since install). Nothing refills them after a wipe until
 * `/me` answers signed-in again.
 *
 * Plain JS copied verbatim by Vite (`public/`), so it is neither bundled nor linted: keep it small.
 */

const VERSION = 'v1';
const SHELL_CACHE = `backlog-shell-${VERSION}`;
const ASSET_CACHE = `backlog-assets-${VERSION}`;
const DATA_CACHE = `backlog-data-${VERSION}`;
const SHELL_KEY = '/';
const SNAPSHOT_HEADER = 'X-Backlog-Snapshot-At';

/** Client routes that render the signed-in app (see App.tsx). Other paths never fall back offline. */
const APP_ROUTES = [/^\/$/, /^\/settings(\/[^/]+)?$/];

/** The reads that paint the board. Keep in sync with the bootstrap and board effects in Board.tsx. */
const SNAPSHOT_PATHS = [
  /^\/api\/auth\/me$/,
  /^\/api\/v1\/boards$/,
  /^\/api\/v1\/settings$/,
  /^\/api\/v1\/plans\/current$/,
  /^\/api\/v1\/boards\/[^/]+\/(tasks|categories|tags|members)$/,
];

self.addEventListener('install', event => {
  event.waitUntil(precacheShell().catch(() => { /* runtime caching still fills in later */ }));
  self.skipWaiting();
});

self.addEventListener('activate', event => {
  event.waitUntil((async () => {
    const keep = new Set([SHELL_CACHE, ASSET_CACHE, DATA_CACHE]);
    for (const name of await caches.keys()) {
      if (name.startsWith('backlog-') && !keep.has(name)) await caches.delete(name);
    }
    if (self.registration.navigationPreload) await self.registration.navigationPreload.enable();
    await self.clients.claim();
  })());
});

self.addEventListener('fetch', event => {
  const request = event.request;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;

  if (request.method !== 'GET') {
    if (request.method === 'POST' && url.pathname === '/api/auth/logout') event.waitUntil(wipe());
    return;
  }
  if (request.mode === 'navigate') {
    if (APP_ROUTES.some(r => r.test(url.pathname))) event.respondWith(navigation(event));
    return;
  }
  if (url.pathname.startsWith('/assets/')) {
    event.respondWith(asset(request));
    return;
  }
  if (SNAPSHOT_PATHS.some(r => r.test(url.pathname))) {
    event.respondWith(snapshotRead(request, url));
  }
});

/** The document plus the scripts and styles it names; the lazy chunks are kept as they load. */
async function precacheShell() {
  // Installing means signed in (the page registers only then), which is what opens the data cache.
  await caches.open(DATA_CACHE);
  const response = await fetch(SHELL_KEY, { cache: 'no-store' });
  if (!response.ok) return;
  const html = await response.clone().text();
  await (await caches.open(SHELL_CACHE)).put(SHELL_KEY, response);
  const assets = [...html.matchAll(/(?:src|href)="(\/assets\/[^"]+)"/g)].map(m => m[1]);
  await (await caches.open(ASSET_CACHE)).addAll(assets);
}

async function navigation(event) {
  try {
    const response = (await event.preloadResponse) || await fetch(event.request);
    if (response.ok && (response.headers.get('Content-Type') || '').includes('text/html')) {
      event.waitUntil(storeShell(response.clone()));
    }
    return response;
  } catch (e) {
    const cached = await caches.match(SHELL_KEY, { cacheName: SHELL_CACHE });
    if (cached) return cached;
    throw e;
  }
}

/** Only while signed in. A new build names new entry assets; the old build's chunks then go. */
async function storeShell(response) {
  if (!await caches.has(DATA_CACHE)) return;
  const html = await response.clone().text();
  const previous = await caches.match(SHELL_KEY, { cacheName: SHELL_CACHE });
  if (previous && entryScript(await previous.text()) !== entryScript(html)) {
    await caches.delete(ASSET_CACHE);
  }
  await (await caches.open(SHELL_CACHE)).put(SHELL_KEY, response);
}

function entryScript(html) {
  const match = /<script[^>]+src="(\/assets\/[^"]+)"/.exec(html);
  return match ? match[1] : null;
}

async function asset(request) {
  // `caches.match`, not `caches.open(…).match`: opening creates the cache, which would bring back
  // an empty one right after a wipe.
  const cached = await caches.match(request, { cacheName: ASSET_CACHE });
  if (cached) return cached;
  const response = await fetch(request);
  if (response.ok && await caches.has(SHELL_CACHE)) {
    await (await caches.open(ASSET_CACHE)).put(request, response.clone());
  }
  return response;
}

async function snapshotRead(request, url) {
  let response;
  try {
    response = await fetch(request);
  } catch (e) {
    const cached = await caches.match(request, { cacheName: DATA_CACHE });
    if (cached) return cached;
    throw e;
  }
  const isMe = url.pathname === '/api/auth/me';
  if (response.status === 401 || (isMe && response.ok && await signedOut(response))) {
    await wipe();
  } else if (response.status === 200 || response.status === 204) {
    // `/me` signed in is what (re)opens the data cache; the other reads only add to it.
    if (isMe || await caches.has(DATA_CACHE)) await storeSnapshot(request, response.clone());
  }
  return response;
}

async function signedOut(response) {
  try {
    return (await response.clone().json()) === null;
  } catch {
    return false;
  }
}

async function storeSnapshot(request, response) {
  const headers = new Headers(response.headers);
  headers.set(SNAPSHOT_HEADER, String(Date.now()));
  const body = response.status === 204 ? null : await response.blob();
  const copy = new Response(body, { status: response.status, statusText: response.statusText, headers });
  await (await caches.open(DATA_CACHE)).put(request, copy);
}

async function wipe() {
  await Promise.all([DATA_CACHE, SHELL_CACHE, ASSET_CACHE].map(name => caches.delete(name)));
}
