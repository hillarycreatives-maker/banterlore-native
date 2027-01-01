import { createClient } from "npm:@supabase/supabase-js@2";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL") ?? "";
const SUPABASE_SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
const GOOGLE_PLAY_SERVICE_ACCOUNT_JSON = Deno.env.get("GOOGLE_PLAY_SERVICE_ACCOUNT_JSON") ?? "";
const GOOGLE_PLAY_PACKAGE_NAME = Deno.env.get("GOOGLE_PLAY_PACKAGE_NAME") ?? "com.banterlore.app";
const GOOGLE_PLAY_CLOUD_PROJECT_NUMBER = Deno.env.get("GOOGLE_PLAY_CLOUD_PROJECT_NUMBER") ?? "542482104553";
const admin = createClient(SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY);

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { ...corsHeaders, "Content-Type": "application/json" } });

const base64Url = (bytes: Uint8Array) =>
  btoa(String.fromCharCode(...bytes)).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");

const utf8 = (value: string) => new TextEncoder().encode(value);

async function sha256(value: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", utf8(value));
  return Array.from(new Uint8Array(digest)).map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function hashRequestIp(req: Request): Promise<string | null> {
  // Only use gateway-provided client-IP headers. Never persist the raw address.
  const ip = (req.headers.get("cf-connecting-ip") || req.headers.get("x-real-ip") || "").trim();
  if (!ip || ip.length > 64) return null;
  const key = await crypto.subtle.importKey(
    "raw",
    utf8(SUPABASE_SERVICE_ROLE_KEY),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const mac = new Uint8Array(await crypto.subtle.sign("HMAC", key, utf8(ip)));
  return Array.from(mac).map((b) => b.toString(16).padStart(2, "0")).join("");
}

// Server-side salt: the app sends SHA-256("banterlore:device:" ||
// ANDROID_ID) only (never the raw ID). We HMAC it again with a
// server-only key so stored device hashes cannot be matched against
// any other service's hashes. The unsalted client hash is passed to
// the RPCs as p_legacy_device_hash solely to recognise rows linked
// before salting; it is not stored in new rows. Do not rotate this
// key without a migration: stored hashes would stop matching devices.
async function saltDeviceHash(clientDeviceHash: string): Promise<string> {
  const salt = Deno.env.get("INVITE_DEVICE_HASH_SALT") || SUPABASE_SERVICE_ROLE_KEY;
  const key = await crypto.subtle.importKey(
    "raw", utf8(salt), { name: "HMAC", hash: "SHA-256" }, false, ["sign"],
  );
  const mac = new Uint8Array(
    await crypto.subtle.sign("HMAC", key, utf8("banterlore:invite-device:v1:" + clientDeviceHash)),
  );
  return Array.from(mac).map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function importServiceKey(pem: string): Promise<CryptoKey> {
  const body = pem.replace(/-----BEGIN PRIVATE KEY-----/g, "").replace(/-----END PRIVATE KEY-----/g, "").replace(/\s/g, "");
  const binary = Uint8Array.from(atob(body), (c) => c.charCodeAt(0));
  return crypto.subtle.importKey("pkcs8", binary, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
}

let cachedGoogleToken: { token: string; expiresAt: number } | null = null;

async function googleAccessToken(): Promise<string> {
  if (cachedGoogleToken && cachedGoogleToken.expiresAt > Date.now() + 60_000) return cachedGoogleToken.token;
  if (!GOOGLE_PLAY_SERVICE_ACCOUNT_JSON) throw new Error("GOOGLE_PLAY_SERVICE_ACCOUNT_JSON is not configured");
  const account = JSON.parse(GOOGLE_PLAY_SERVICE_ACCOUNT_JSON);
  if (!account.client_email || !account.private_key) throw new Error("Google Play service account JSON is incomplete");
  const now = Math.floor(Date.now() / 1000);
  const header = base64Url(utf8(JSON.stringify({ alg: "RS256", typ: "JWT" })));
  const claims = base64Url(utf8(JSON.stringify({
    iss: account.client_email,
    scope: "https://www.googleapis.com/auth/playintegrity",
    aud: account.token_uri || "https://oauth2.googleapis.com/token",
    iat: now,
    exp: now + 3600,
  })));
  const signingInput = header + "." + claims;
  const key = await importServiceKey(account.private_key);
  const signature = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, utf8(signingInput)));
  const assertion = signingInput + "." + base64Url(signature);
  const tokenResponse = await fetch(account.token_uri || "https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion }),
  });
  const tokenJson = await tokenResponse.json();
  if (!tokenResponse.ok || !tokenJson.access_token) throw new Error("Could not obtain Google Play Integrity access token");
  cachedGoogleToken = { token: tokenJson.access_token, expiresAt: Date.now() + Number(tokenJson.expires_in || 3600) * 1000 };
  return tokenJson.access_token;
}

async function decodeIntegrityToken(token: string, expectedRequestHash: string) {
  const accessToken = await googleAccessToken();
  const response = await fetch(
    `https://playintegrity.googleapis.com/v1/${encodeURIComponent(GOOGLE_PLAY_PACKAGE_NAME)}:decodeIntegrityToken`,
    {
      method: "POST",
      headers: { Authorization: `Bearer ${accessToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ integrityToken: token }),
    },
  );
  const decoded = await response.json();
  if (!response.ok) throw new Error("Google Play Integrity token verification failed");
  const payload = decoded.tokenPayloadExternal;
  const details = payload?.requestDetails || {};
  if (details.requestPackageName !== GOOGLE_PLAY_PACKAGE_NAME) throw new Error("Integrity token package mismatch");
  if (details.requestHash !== expectedRequestHash) throw new Error("Integrity request hash mismatch");
  const tokenTimestamp = Number(details.timestampMillis || 0);
  if (!tokenTimestamp || Math.abs(Date.now() - tokenTimestamp) > 5 * 60 * 1000) throw new Error("Integrity token expired");
  const appVerdict = payload?.appIntegrity?.appRecognitionVerdict;
  const licensingVerdict = payload?.accountDetails?.appLicensingVerdict;
  const deviceVerdicts: string[] = payload?.deviceIntegrity?.deviceRecognitionVerdict || [];
  if (appVerdict !== "PLAY_RECOGNIZED") throw new Error("BanterLore was not recognized as the Play-installed app");
  if (licensingVerdict !== "LICENSED") throw new Error("Google Play account licensing check failed");
  if (!deviceVerdicts.includes("MEETS_DEVICE_INTEGRITY") && !deviceVerdicts.includes("MEETS_STRONG_INTEGRITY")) {
    throw new Error("Device integrity requirements were not met");
  }
  return {
    integrityVerdict: deviceVerdicts.includes("MEETS_STRONG_INTEGRITY") ? "MEETS_STRONG_INTEGRITY" : "MEETS_DEVICE_INTEGRITY",
    appRecognitionVerdict: "PLAY_RECOGNIZED",
    licensingVerdict: "LICENSED",
  };
}

async function requireUser(req: Request) {
  const token = (req.headers.get("Authorization") || "").replace(/^Bearer\s+/i, "").trim();
  if (!token) throw new Error("Authentication required");
  const { data, error } = await admin.auth.getUser(token);
  if (error || !data.user) throw new Error("Invalid user session");
  return data.user;
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
  if (!SUPABASE_URL || !SUPABASE_SERVICE_ROLE_KEY) return json({ error: "Server configuration missing" }, 500);
  if (!GOOGLE_PLAY_SERVICE_ACCOUNT_JSON) return json({ error: "Play Integrity server verification is not configured yet" }, 503);

  try {
    const body = await req.json();
    const action = String(body?.action || "");
    const integrityToken = String(body?.integrity_token || "");
    const requestHash = String(body?.request_hash || "");
    const deviceHash = String(body?.device_hash || "");
    if (!integrityToken || !/^[a-f0-9]{64}$/i.test(requestHash) || !/^[a-f0-9]{64}$/i.test(deviceHash)) {
      return json({ error: "A valid Play Integrity token, request hash and device hash are required" }, 400);
    }

    let expected: string;
    if (action === "capture_install") {
      const inviterId = String(body?.inviter_user_id || "");
      if (!/^[0-9a-f-]{36}$/i.test(inviterId)) return json({ error: "Invalid inviter" }, 400);
      const installBeginMs = Number(body?.install_begin_ms || 0);
      const referrerClickMs = Number(body?.referrer_click_ms || 0);
      expected = await sha256(`capture_install|${inviterId}|${deviceHash}|${installBeginMs}|${referrerClickMs}`);
      if (expected !== requestHash) return json({ error: "Attribution request hash mismatch" }, 400);
      const integrity = await decodeIntegrityToken(integrityToken, expected);
      const ipHash = await hashRequestIp(req);
      const { data, error } = await admin.rpc("invite_win_capture_install", {
        p_inviter_user_id: inviterId,
        p_device_hash: await saltDeviceHash(deviceHash),
        p_legacy_device_hash: deviceHash,
        p_install_begin_at: installBeginMs > 0 ? new Date(installBeginMs).toISOString() : null,
        p_referrer_click_at: referrerClickMs > 0 ? new Date(referrerClickMs).toISOString() : null,
        p_integrity_verdict: integrity.integrityVerdict,
        p_app_recognition_verdict: integrity.appRecognitionVerdict,
        p_licensing_verdict: integrity.licensingVerdict,
        p_source: "play_install_referrer",
        p_ip_hash: ipHash,
      });
      if (error) throw error;
      return json(data);
    }

    if (action === "complete_registration") {
      const user = await requireUser(req);
      expected = await sha256(`complete_registration|${user.id}|${deviceHash}`);
      if (expected !== requestHash) return json({ error: "Registration request hash mismatch" }, 400);
      const integrity = await decodeIntegrityToken(integrityToken, expected);
      const { data, error } = await admin.rpc("invite_win_complete_registration", {
        p_user_id: user.id,
        p_device_hash: await saltDeviceHash(deviceHash),
        p_legacy_device_hash: deviceHash,
        p_integrity_verdict: integrity.integrityVerdict,
        p_app_recognition_verdict: integrity.appRecognitionVerdict,
        p_licensing_verdict: integrity.licensingVerdict,
      });
      if (error) throw error;
      return json(data);
    }

    if (action === "link_device") {
      // Bind the signed-in account to this device, but only with a fresh
      // Play Integrity verdict: an unverified hash could be planted to
      // hide a self-invite device.
      const user = await requireUser(req);
      expected = await sha256(`link_device|${user.id}|${deviceHash}`);
      if (expected !== requestHash) return json({ error: "Device link request hash mismatch" }, 400);
      await decodeIntegrityToken(integrityToken, expected);
      const { data, error } = await admin.rpc("invite_win_link_device", {
        p_user_id: user.id,
        p_device_hash: await saltDeviceHash(deviceHash),
        p_legacy_device_hash: deviceHash,
      });
      if (error) throw error;
      return json(data);
    }

    return json({ error: "Unknown action" }, 400);
  } catch (error) {
    console.error("invite-win-attribution error:", error instanceof Error ? error.message : "unknown");
    return json({ error: error instanceof Error ? error.message : "Attribution failed" }, 400);
  }
});
