/* BanterLore FCM background message handler */
importScripts("https://www.gstatic.com/firebasejs/10.12.2/firebase-app-compat.js");
importScripts("https://www.gstatic.com/firebasejs/10.12.2/firebase-messaging-compat.js");

firebase.initializeApp({
  apiKey: "AIzaSyCkAO2pgEu8jwiwHOUY_kqUHCysI-8oY_c",
  authDomain: "banterlore-ent.firebaseapp.com",
  projectId: "banterlore-ent",
  storageBucket: "banterlore-ent.firebasestorage.app",
  messagingSenderId: "542482104553",
  appId: "1:542482104553:android:38cdf261ad261bfe337078",
});

const messaging = firebase.messaging();

function sanitizePushUrl(raw) {
  if (!raw || typeof raw !== "string") return "https://banterlore.app/notifications";
  let clean = raw.trim();
  clean = clean.replace(/https?:\/\/[a-zA-Z0-9_.-]*vercel\.app/gi, "https://banterlore.app");
  clean = clean.replace(/https?:\/\/banterlore0updates[^\/]+/gi, "https://banterlore.app");
  clean = clean.replace(/https?:\/\/banterlore\.lovable\.app/gi, "https://banterlore.app");
  if (clean === "https://banterlore.app/auth" || clean === "/auth" || clean.endsWith("/auth")) {
    return "https://banterlore.app/notifications";
  }
  if (clean.startsWith("/")) return `https://banterlore.app${clean}`;
  return clean;
}

messaging.onBackgroundMessage((payload) => {
  const title = (payload.notification && payload.notification.title) || (payload.data && payload.data.title) || "BanterLore";
  const body = (payload.notification && payload.notification.body) || (payload.data && payload.data.body) || "";
  const rawUrl = (payload.data && payload.data.url) || "/notifications";
  const url = sanitizePushUrl(rawUrl);
  self.registration.showNotification(title, {
    body,
    icon: "/icon-192.png",
    badge: "/icon-192.png",
    data: { url },
    tag: (payload.data && payload.data.tag) || "banterlore",
  });
});

self.addEventListener("notificationclick", (event) => {
  event.notification.close();
  const rawUrl = (event.notification.data && event.notification.data.url) || "/notifications";
  const url = sanitizePushUrl(rawUrl);
  event.waitUntil(
    clients.matchAll({ type: "window", includeUncontrolled: true }).then((list) => {
      for (const client of list) {
        if ("focus" in client) {
          client.navigate(url).catch(() => {});
          return client.focus();
        }
      }
      if (clients.openWindow) return clients.openWindow(url);
    })
  );
});