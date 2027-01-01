// Subscribe callback_url guard (workstream D gap).
// The web client now sends https://banterlore.app/ (in the Android WebView
// window.location.origin is appassets.androidplatform.net, not a real host
// in a Custom Tab). The Edge Function must not trust the client value:
// only banterlore.app https callbacks are passed to Paystack, anything
// else falls back to the site root. Drop this into the existing
// subscribe-user function and use resolveSubscribeCallbackUrl(body.callback_url).
export const SUBSCRIBE_CALLBACK_FALLBACK = "https://banterlore.app/";

export function resolveSubscribeCallbackUrl(raw: unknown): string {
  if (typeof raw !== "string" || raw.trim() === "") {
    return SUBSCRIBE_CALLBACK_FALLBACK;
  }
  let url: URL;
  try {
    url = new URL(raw.trim());
  } catch {
    return SUBSCRIBE_CALLBACK_FALLBACK;
  }
  const host = url.hostname.toLowerCase();
  if (url.protocol !== "https:" ||
      (host !== "banterlore.app" && host !== "www.banterlore.app")) {
    return SUBSCRIBE_CALLBACK_FALLBACK;
  }
  return url.toString();
}
