import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const ALLOWED_ORIGINS = new Set([
  "https://banterlore.app",
  "https://www.banterlore.app",
  "https://appassets.androidplatform.net",
  "http://localhost:5173",
  "http://localhost:8080",
]);

function cors(req: Request) {
  const origin = req.headers.get("origin") || "";
  return {
    "Access-Control-Allow-Origin": ALLOWED_ORIGINS.has(origin) ? origin : "https://banterlore.app",
    "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "POST, OPTIONS",
    "Vary": "Origin",
  };
}
const json = (req: Request, body: Record<string, unknown>, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { ...cors(req), "Content-Type": "application/json", "Cache-Control": "no-store" },
  });

function constantTimeEqual(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let difference = 0;
  for (let i = 0; i < a.length; i++) difference |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return difference === 0;
}

async function consumeAttempt(admin: ReturnType<typeof createClient>, userId: string, type: string) {
  const key = userId;
  const action = `admin_pin_${type}`;
  const now = Date.now();
  const windowMs = 15 * 60 * 1000;
  const { data, error } = await admin.from("rate_limits")
    .select("id,hit_count,window_start")
    .eq("ip_or_user", key).eq("action", action).maybeSingle();
  if (error) throw error;

  const windowStart = data?.window_start ? new Date(data.window_start).getTime() : 0;
  const expired = !data || !Number.isFinite(windowStart) || now - windowStart >= windowMs;
  const hits = expired ? 1 : Number(data.hit_count || 0) + 1;
  if (hits > 5) return { allowed: false, id: data?.id || null };

  const values = {
    ip_or_user: key,
    action,
    hit_count: hits,
    window_start: expired ? new Date(now).toISOString() : data.window_start,
  };
  const { error: writeError } = await admin.from("rate_limits")
    .upsert(values, { onConflict: "ip_or_user,action" });
  if (writeError) throw writeError;
  return { allowed: true, id: data?.id || null };
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response(null, { headers: cors(req) });
  if (req.method !== "POST") return json(req, { error: "Method not allowed" }, 405);

  try {
    const authorization = req.headers.get("Authorization") || "";
    if (!authorization.startsWith("Bearer ")) return json(req, { error: "Unauthorized" }, 401);

    const url = Deno.env.get("SUPABASE_URL") || "";
    const anon = Deno.env.get("SUPABASE_ANON_KEY") || "";
    const service = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";
    if (!url || !anon || !service) return json(req, { error: "Server configuration error" }, 500);

    const userClient = createClient(url, anon, {
      global: { headers: { Authorization: authorization } },
      auth: { persistSession: false, autoRefreshToken: false },
    });
    const { data: authData, error: authError } = await userClient.auth.getUser();
    if (authError || !authData?.user) return json(req, { error: "Unauthorized" }, 401);

    const admin = createClient(url, service, {
      auth: { persistSession: false, autoRefreshToken: false },
    });
    const { data: roles, error: roleError } = await admin.from("user_roles")
      .select("role").eq("user_id", authData.user.id);
    if (roleError) return json(req, { error: "Could not verify administrator role" }, 500);
    if (!(roles || []).some((r: any) => ["admin", "super_admin"].includes(String(r.role)))) {
      return json(req, { error: "Forbidden" }, 403);
    }

    let body: Record<string, unknown>;
    try { body = await req.json(); } catch { return json(req, { error: "Invalid JSON" }, 400); }
    const pin = typeof body.pin === "string" ? body.pin : "";
    const type = typeof body.type === "string" ? body.type : "";
    if (!["access", "action"].includes(type) || pin.length < 4 || pin.length > 128) {
      return json(req, { valid: false }, 400);
    }

    const limit = await consumeAttempt(admin, authData.user.id, type);
    if (!limit.allowed) return json(req, { error: "Too many PIN attempts. Try again in 15 minutes.", valid: false }, 429);

    const expected = Deno.env.get(type === "access" ? "ADMIN_ACCESS_PIN" : "ADMIN_ACTION_PIN") || "";
    if (!expected) return json(req, { error: "Admin PIN is not configured on the server" }, 500);
    const valid = constantTimeEqual(pin, expected);
    if (valid) {
      await admin.from("rate_limits").delete()
        .eq("ip_or_user", authData.user.id).eq("action", `admin_pin_${type}`);
    }
    return json(req, { valid });
  } catch (error) {
    console.error("[verify-admin-pin] request failed:", error instanceof Error ? error.message : "unknown error");
    return json(req, { error: "Internal server error" }, 500);
  }
});
