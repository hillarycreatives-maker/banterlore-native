/* BanterLore OneSignal Service Worker */

const CANONICAL_ORIGIN = "https://banterlore.app";

function sanitizePushUrl(rawUrl) {
  if (!rawUrl || typeof rawUrl !== "string") {
    return `${CANONICAL_ORIGIN}/notifications`;
  }
  let clean = rawUrl.trim();
  // Strip any old vercel or staging preview domains
  clean = clean.replace(/https?:\/\/[a-zA-Z0-9_.-]*vercel\.app/gi, CANONICAL_ORIGIN);
  clean = clean.replace(/https?:\/\/banterlore0updates[^\/]+/gi, CANONICAL_ORIGIN);
  clean = clean.replace(/https?:\/\/banterlore\.lovable\.app/gi, CANONICAL_ORIGIN);
  clean = clean.replace(/https?:\/\/[a-zA-Z0-9_.-]*lovableproject\.com/gi, CANONICAL_ORIGIN);

  // If pointing to /auth, redirect to /notifications instead so users aren't sent to login screen
  if (clean === `${CANONICAL_ORIGIN}/auth` || clean === "/auth" || clean.endsWith("/auth")) {
    clean = `${CANONICAL_ORIGIN}/notifications`;
  }

  if (clean.startsWith("/")) {
    clean = `${CANONICAL_ORIGIN}${clean}`;
  } else if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
    clean = `${CANONICAL_ORIGIN}/${clean}`;
  }

  return clean;
}

// Intercept self.clients.openWindow so OneSignalSDK cannot open legacy Vercel/auth domains
if (self.clients && typeof self.clients.openWindow === "function") {
  const nativeOpenWindow = self.clients.openWindow.bind(self.clients);
  self.clients.openWindow = function(targetUrl) {
    const finalUrl = sanitizePushUrl(targetUrl);
    return nativeOpenWindow(finalUrl);
  };
}

// Intercept WindowClient.prototype.navigate
try {
  if (self.WindowClient && self.WindowClient.prototype && typeof self.WindowClient.prototype.navigate === "function") {
    const nativeNavigate = self.WindowClient.prototype.navigate;
    self.WindowClient.prototype.navigate = function(targetUrl) {
      const finalUrl = sanitizePushUrl(targetUrl);
      return nativeNavigate.call(this, finalUrl);
    };
  }
} catch (e) {}

// Intercept showNotification to sanitize stored notification data before display
try {
  if (self.ServiceWorkerRegistration && self.ServiceWorkerRegistration.prototype && typeof self.ServiceWorkerRegistration.prototype.showNotification === "function") {
    const nativeShow = self.ServiceWorkerRegistration.prototype.showNotification;
    self.ServiceWorkerRegistration.prototype.showNotification = function(title, options) {
      try {
        if (options && options.data) {
          if (typeof options.data.launchURL === "string") {
            options.data.launchURL = sanitizePushUrl(options.data.launchURL);
          }
          if (typeof options.data.url === "string") {
            options.data.url = sanitizePushUrl(options.data.url);
          }
        }
      } catch (err) {}
      return nativeShow.call(this, title, options);
    };
  }
} catch (e) {}

// Import the official OneSignal Web SDK worker
importScripts("https://cdn.onesignal.com/sdks/web/v16/OneSignalSDK.sw.js");