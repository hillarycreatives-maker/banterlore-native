// verify-admin-pin — replacement for the live function whose PIN was a
// literal in source (audit 2027-01-01, High). Prepared, NOT deployed.
//
// Changes vs live:
//  - PIN comes from the ADMIN_PIN function secret only. No literal, no
//    fallback: if the secret is unset this fails closed with 500.
//  - Super-admin only (decision: Admin Center = Hillary as super_admin).
//    Role is read from user_roles with the caller's JWT (RLS own-or-admin).
//  - Constant-time PIN compare; generic error for wrong PIN / wrong role.
// Contract preserved: POST {pin, type:"access"|"action"} with user JWT,
// verify_jwt=true. Response shape {success:true} / {error} — confirm the
// web bundle expects exactly this before deploying (notes-web §1).
// Deploy steps: set ADMIN_PIN secret to a NEW pin (old literal is burned:
// it shipped in source), deploy, then Hillary tests Admin Center entry.
import { createClient } from "jsr:@supabase/supabase-js@2";

const origins = new Set([
  "https://banterlore.app",
  "https://www.banterlore.app",
  "https://appassets.androidplatform.net",
  "http://localhost:5173",
  "http://localhost:8080",
]);
const cors = (req: Request) => {
  const o = req.headers.get("origin") || "";
  return {
    "Access-Control-Allow-Origin": origins.has(o) ? o : "https://banterlore.app",
    "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "POST, OPTIONS",
    "Vary": "Origin",
    "Content-Type": "application/json",
    "Cache-Control": "no-store",
  };
};
const json = (req: Request, body: Record<string, unknown>, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: cors(req) });

// Length-independent constant-time compare over UTF-8 bytes.
export function timingSafeEqual(a: string, b: string): boolean {
  const ea = new TextEncoder().encode(a);
  const eb = new TextEncoder().encode(b);
  let diff = ea.length ^ eb.length;
  const len = Math.max(ea.length, eb.length);
  for (let i = 0; i < len; i++) {
    diff |= (ea[i % Math.max(ea.length, 1)] ?? 0) ^ (eb[i % Math.max(eb.length, 1)] ?? 0);
  }
  return diff === 0 && ea.length === eb.length;
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors(req) });
  if (req.method !== "POST") return json(req, { error: "Method not allowed" }, 405);

  const expectedPin = Deno.env.get("ADMIN_PIN") || "";
  const url = Deno.env.get("SUPABASE_URL") || "";
  const anon = Deno.env.get("SUPABASE_ANON_KEY") || "";
  if (!expectedPin || !url || !anon) {
    // Fail closed: never fall back to a baked-in PIN.
    return json(req, { error: "Admin PIN not configured" }, 500);
  }

  const authorization = req.headers.get("Authorization") || "";
  if (!authorization.startsWith("Bearer ")) {
    return json(req, { error: "Authentication required" }, 401);
  }
  const client = createClient(url, anon, {
    global: { headers: { Authorization: authorization } },
    auth: { persistSession: false, autoRefreshToken: false },
  });
  const { data: authData, error: authError } = await client.auth.getUser();
  if (authError || !authData?.user) return json(req, { error: "Invalid session" }, 401);

  let body: Record<string, unknown>;
  try {
    body = await req.json();
  } catch {
    return json(req, { error: "Invalid JSON body" }, 400);
  }
  const pin = typeof body.pin === "string" ? body.pin : "";
  const type = body.type === "action" ? "action" : "access";
  void type; // same secret gates access + action, as before

  const { data: roles, error: roleError } = await client
    .from("user_roles")
    .select("role")
    .eq("user_id", authData.user.id);
  const isSuperAdmin = !roleError &&
    (roles ?? []).some((r: { role: string }) => r.role === "super_admin");
  if (!isSuperAdmin || !timingSafeEqual(pin, expectedPin)) {
    // One generic error: do not reveal whether role or PIN failed.
    // NOTE: live function also rate-limited via rate_limits table; keep that
    // behaviour by re-adding its exact insert once its columns are dumped
    // (docs/SAFETY_FIXES.md) — do not deploy without rate limiting.
    return json(req, { error: "Invalid PIN" }, 403);
  }
  return json(req, { success: true });
});
