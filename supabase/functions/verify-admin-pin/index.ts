// verify-admin-pin — MERGED, prepared 2027-01-01, NOT deployed.
//
// Live v6 (ACTIVE, verify_jwt=true) already reads ADMIN_ACCESS_PIN /
// ADMIN_ACTION_PIN from function secrets, rate-limits 5 attempts / 15 min
// per user+type via rate_limits, and answers {valid}. The combined-build
// package version used a single ADMIN_PIN secret, had no rate limiting, and
// answered {success} — deploying it as-is would have broken the PIN gate
// (new unset secret, client reads result.valid). This merge keeps the live
// contract and secrets, and adopts from the package: super_admin only
// (live also allowed "admin"; zero admin rows exist today) and a
// length-independent constant-time compare. Full analysis: package README.
//
// Deploy (only on Hillary's go-ahead): name "verify-admin-pin",
// entrypoint index.ts, files index.ts + pin.ts, verify_jwt=true.
// No secret changes needed: ADMIN_ACCESS_PIN / ADMIN_ACTION_PIN stay as-is.
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";
import {
  decideRateLimit,
  handleVerifyAdminPin,
  type PinType,
} from "./pin.ts";

const url = Deno.env.get("SUPABASE_URL") || "";
const anon = Deno.env.get("SUPABASE_ANON_KEY") || "";
const service = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";

// Service-role client for user_roles + rate_limits, as in live v6. Every
// query below is scoped to the authenticated caller's own user id.
const admin = url && service
  ? createClient(url, service, {
    auth: { persistSession: false, autoRefreshToken: false },
  })
  : null;

async function consumeAttempt(userId: string, type: PinType) {
  const action = `admin_pin_${type}`;
  const { data, error } = await admin!.from("rate_limits")
    .select("id,hit_count,window_start")
    .eq("ip_or_user", userId).eq("action", action).maybeSingle();
  if (error) throw error;

  const decision = decideRateLimit(data, Date.now());
  if (!decision.allowed) return { allowed: false };

  const { error: writeError } = await admin!.from("rate_limits")
    .upsert({
      ip_or_user: userId,
      action,
      hit_count: decision.hits,
      window_start: decision.windowStartIso,
    }, { onConflict: "ip_or_user,action" });
  if (writeError) throw writeError;
  return { allowed: true };
}

Deno.serve((req: Request) =>
  handleVerifyAdminPin(req, {
    isConfigured: () => Boolean(url && anon && service && admin),
    getUserId: async (authorization) => {
      const userClient = createClient(url, anon, {
        global: { headers: { Authorization: authorization } },
        auth: { persistSession: false, autoRefreshToken: false },
      });
      const { data, error } = await userClient.auth.getUser();
      return error || !data?.user ? null : data.user.id;
    },
    getRoles: async (userId) => {
      const { data, error } = await admin!.from("user_roles")
        .select("role").eq("user_id", userId);
      if (error) throw error;
      return (data ?? []).map((r: { role: string }) => String(r.role));
    },
    getSecret: (name) => Deno.env.get(name) || "",
    consumeAttempt,
    clearAttempts: async (userId, type) => {
      const { error } = await admin!.from("rate_limits").delete()
        .eq("ip_or_user", userId).eq("action", `admin_pin_${type}`);
      if (error) throw error;
    },
  })
);
