// BanterLore service worker — offline media cache for home feed, music and video.
// Import OneSignal Worker SDK so push events are processed on any browser/device
try {
  importScripts("https://cdn.onesignal.com/sdks/web/v16/OneSignalSDK.sw.js");
} catch (e) {
  // Graceful fallback if offline
}

// Strategy:
//  - Navigation requests: network-first, fall back to cached index.html (offline shell).
//  - Media (Supabase storage media-uploads / story-covers / character-images / ai-generations):
//    cache-first, runtime cache, capped at ~500 MB total (best-effort eviction).
//  - Everything else: network-first, no cache (avoids stale JS/CSS during deploys).

const MEDIA_CACHE = "bl-media-v2";
const SHELL_CACHE = "bl-shell-v2";
const MAX_BYTES   = 500 * 1024 * 1024; // ~500 MB
const MAX_ENTRIES = 800;               // hard cap fallback

const MEDIA_HOST_RE = /\/(storage\/v1\/object\/public\/|)(media-uploads|story-covers|story-media|character-images|ai-generations|audio-uploads|voice-notes|chat-media|avatars|covers)\//;

self.addEventListener("install", (e) => {
  self.skipWaiting();
  e.waitUntil(caches.open(SHELL_CACHE).then((c) => c.add("/")));
});

self.addEventListener("activate", (e) => {
  e.waitUntil((async () => {
    const keep = new Set([MEDIA_CACHE, SHELL_CACHE]);
    const names = await caches.keys();
    await Promise.all(names.filter((n) => !keep.has(n)).map((n) => caches.delete(n)));
    await self.clients.claim();
  })());
});

// Trim cache to stay under MAX_BYTES (best-effort: counts Content-Length when present).
async function trimCache(cacheName) {
  const cache = await caches.open(cacheName);
  const reqs  = await cache.keys();
  if (reqs.length <= MAX_ENTRIES / 2) return;

  let total = 0;
  const sized = [];
  for (const r of reqs) {
    const res = await cache.match(r);
    const len = parseInt(res?.headers.get("content-length") || "0", 10) || 0;
    sized.push({ req: r, len });
    total += len;
  }
  // Evict oldest (FIFO from cache.keys order) until under cap
  let i = 0;
  while ((total > MAX_BYTES || sized.length - i > MAX_ENTRIES) && i < sized.length) {
    await cache.delete(sized[i].req);
    total -= sized[i].len;
    i++;
  }
}

async function cacheFirstMedia(request) {
  const cache = await caches.open(MEDIA_CACHE);
  const rangeHeader = request.headers.get("range");
  if (rangeHeader) {
    const cachedFull = await cache.match(request.url);
    const fullLen = parseInt(cachedFull?.headers?.get("content-length") || "0", 10);
    if (cachedFull && cachedFull.status === 200 && fullLen <= 20 * 1024 * 1024) {
      try {
        const buf = await cachedFull.arrayBuffer();
        const total = buf.byteLength;
        const m = /bytes=(\d+)-(\d*)/.exec(rangeHeader);
        if (m && total > 0) {
          const start = Math.min(parseInt(m[1], 10) || 0, Math.max(0, total - 1));
          const requestedEnd = m[2] ? parseInt(m[2], 10) : total - 1;
          const end = Math.min(requestedEnd, total - 1);
          if (end >= start) {
            const slice = buf.slice(start, end + 1);
            const headers = new Headers(cachedFull.headers);
            headers.set("Content-Range", `bytes ${start}-${end}/${total}`);
            headers.set("Content-Length", String(slice.byteLength));
            headers.set("Accept-Ranges", "bytes");
            return new Response(slice, { status: 206, statusText: "Partial Content", headers });
          }
        }
      } catch {}
    }
    return fetch(request);
  }

  const hit = await cache.match(request);
  if (hit) return hit;
  try {
    const resp = await fetch(request);
    if (resp && resp.status === 200 && resp.type !== "opaqueredirect") {
      cache.put(request, resp.clone()).then(() => trimCache(MEDIA_CACHE)).catch(() => {});
    }
    return resp;
  } catch (e) {
    return hit || Response.error();
  }
}

async function networkFirstNav(request) {
  try {
    const resp = await fetch(request);
    if (resp && resp.ok) return resp;
    const cache = await caches.open(SHELL_CACHE);
    const shell = await cache.match("/");
    return shell || resp;
  } catch (e) {
    const cache = await caches.open(SHELL_CACHE);
    const shell = await cache.match("/");
    return shell || new Response("Offline", { status: 503 });
  }
}

self.addEventListener("fetch", (event) => {
  const req = event.request;
  if (req.method !== "GET") return;

  const url = new URL(req.url);

  // Cache same-origin navigation + Supabase, R2, and static emoji/GIF CDN media.
  const isCdn =
    url.hostname === "assets.buzzbee.company" ||
    url.hostname.includes("r2.dev") ||
    url.hostname.endsWith(".supabase.co") ||
    url.hostname === "fonts.gstatic.com" ||
    url.hostname.endsWith(".giphy.com");

  const isMedia =
    MEDIA_HOST_RE.test(url.pathname) ||
    (isCdn && (
      url.pathname.includes("/media-uploads/") ||
      url.pathname.includes("/avatars/") ||
      url.pathname.includes("/covers/") ||
      url.pathname.includes("/notoemoji/") ||
      /\.(jpg|jpeg|png|webp|avif|gif|mp4|webm|m4a|mp3|ogg|aac|m3u8|ts)$/i.test(url.pathname)
    ));

  if (req.mode === "navigate") {
    event.respondWith(networkFirstNav(req));
    return;
  }

  if (isMedia) {
    event.respondWith(cacheFirstMedia(req));
    return;
  }
  // default: pass-through
});

// Manual prefetch: pages can post a list of URLs to warm the cache for offline use.
// Used by HomeFeed (cache feed media) and ChapterReader (cache unlocked chapter pages).
self.addEventListener("message", (event) => {
  const data = event.data || {};
  if (data.type === "PREFETCH_MEDIA" && Array.isArray(data.urls)) {
    event.waitUntil((async () => {
      const cache = await caches.open(MEDIA_CACHE);
      await Promise.all(
        data.urls.slice(0, 50).map(async (u) => {
          try {
            const existing = await cache.match(u);
            if (existing) return;
            const r = await fetch(u, { mode: "cors" });
            if (r && r.status === 200) await cache.put(u, r);
          } catch {}
        })
      );
      await trimCache(MEDIA_CACHE);
    })());
  }
  if (data.type === "CLEAR_MEDIA_CACHE") {
    event.waitUntil(caches.delete(MEDIA_CACHE));
  }
});

// Native Push & Notification Click handling for device alerts
const sanitizeAppUrl = (raw) => {
  if (!raw || typeof raw !== "string") return "/notifications";
  let clean = raw.trim();
  clean = clean.replace(/https?:\/\/[a-zA-Z0-9_.-]*vercel\.app/gi, "https://banterlore.app");
  clean = clean.replace(/https?:\/\/banterlore0updates[^\/]+/gi, "https://banterlore.app");
  clean = clean.replace(/https?:\/\/banterlore\.lovable\.app/gi, "https://banterlore.app");
  if (clean === "https://banterlore.app/auth" || clean === "/auth" || clean.endsWith("/auth")) {
    return "https://banterlore.app/notifications";
  }
  if (clean.startsWith("#")) return `https://banterlore.app/${clean}`;
  return clean;
};

self.addEventListener("push", (event) => {
  if (!event.data) return;
  try {
    const payload = event.data.json();
    const title = payload.title || payload.heading || "BanterLore 🔔";
    const rawUrl = payload.url || payload.action_url || payload.data?.url || "/notifications";
    const sanitizedUrl = sanitizeAppUrl(rawUrl);

    const options = {
      body: payload.body || payload.message || payload.content || "",
      icon: payload.icon || "/favicon.png",
      badge: payload.badge || "/favicon.png",
      data: {
        url: sanitizedUrl,
      },
      vibrate: [200, 100, 200],
      tag: payload.tag || "banterlore-notification",
      renotify: true,
    };
    event.waitUntil(self.registration.showNotification(title, options));
  } catch {
    const text = event.data.text();
    event.waitUntil(
      self.registration.showNotification("BanterLore 🔔", {
        body: text,
        icon: "/favicon.png",
        data: { url: "/notifications" },
      })
    );
  }
});

self.addEventListener("notificationclick", (event) => {
  event.notification.close();
  const rawUrl = event.notification.data?.url || "/notifications";
  const urlToOpen = sanitizeAppUrl(rawUrl);

  event.waitUntil(
    self.clients.matchAll({ type: "window", includeUncontrolled: true }).then((windowClients) => {
      for (const client of windowClients) {
        if (client.url.includes("banterlore.app") || client.url.includes(self.location.origin)) {
          if ("navigate" in client) {
            client.navigate(urlToOpen);
          }
          if ("focus" in client) {
            return client.focus();
          }
        }
      }
      if (self.clients.openWindow) {
        return self.clients.openWindow(urlToOpen);
      }
    })
  );
});

