// Keeps the app shell available offline; Firestore keeps the data offline on its own.
// Bump VERSION with every deploy that changes these files.
const VERSION = "libreta-web-19";
const SHELL = [
  "./", "index.html", "app.js", "pdf.js", "style.css", "manifest.webmanifest",
  "icons/icon-192.png", "icons/apple-touch-icon.png", "icons/logo-white.png",
  "leaflet/leaflet.js", "leaflet/leaflet.css",
];

self.addEventListener("install", (event) => {
  event.waitUntil(caches.open(VERSION).then((cache) => cache.addAll(SHELL)).then(() => self.skipWaiting()));
});

self.addEventListener("activate", (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(keys.filter((k) => k !== VERSION).map((k) => caches.delete(k))))
      .then(() => self.clients.claim()),
  );
});

// Network first for our own files (fresh after a deploy), cache when offline. Firebase requests pass through.
self.addEventListener("fetch", (event) => {
  const url = new URL(event.request.url);
  if (event.request.method !== "GET" || url.origin !== location.origin) return;
  event.respondWith(
    fetch(event.request)
      .then((response) => {
        const copy = response.clone();
        caches.open(VERSION).then((cache) => cache.put(event.request, copy));
        return response;
      })
      .catch(() => caches.match(event.request).then((hit) => hit || caches.match("index.html"))),
  );
});
