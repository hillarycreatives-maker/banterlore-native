// verify-admin-pin — merged pure logic + request handler (no Deno / Supabase
// imports, so it is unit-testable under Node and Deno alike).
//
// Merge of live v6 and the combined-build package version. See
// ../../../../README.md in this package for the full diff and deploy notes.
// Preserved from live v6: secret names ADMIN_ACCESS_PIN / ADMIN_ACTION_PIN,
// 5 attempts / 15 minutes per user+type in rate_limits, {valid} response
// contract, CORS allowlist, status codes. Adopted from the package:
// super_admin only, length-independent constant-time compare, fail closed.

export const ALLOWED_ORIGINS = new Set([
  "https://banterlore.app",
  "https://www.banterlore.app",
  "https://appassets.androidplatform.net",
  "http://localhost:5173",
  "http://localhost:8080",
]);

export const RATE_LIMIT_MAX = 5;
export const RATE_LIMIT_WINDOW_MS = 15 * 60 * 1000;

export type PinType = "access" | "action";

export function secretNameForType(type: PinType): string {
  return type === "access" ? "ADMIN_ACCESS_PIN" : "ADMIN_ACTION_PIN";
}

export function corsHeaders(req: Request): Record<string, string> {
  const origin = req.headers.get("origin") || "";
  return {
    "Access-Control-Allow-Origin": ALLOWED_ORIGINS.has(origin)
      ? origin
      : "https://banterlore.app",
    "Access-Control-Allow-Headers":
      "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "POST, OPTIONS",
    "Vary": "Origin",
  };
}

export function jsonResponse(
  req: Request,
  body: Record<string, unknown>,
  status = 200,
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      ...corsHeaders(req),
      "Content-Type": "application/json",
      "Cache-Control": "no-store",
    },
  });
}

// Length-independent constant-time compare over UTF-8 bytes (package version;
// live v6 returned early on length mismatch).
export function timingSafeEqual(a: string, b: string): boolean {
  const ea = new TextEncoder().encode(a);
  const eb = new TextEncoder().encode(b);
  let diff = ea.length ^ eb.length;
  const len = Math.max(ea.length, eb.length);
  for (let i = 0; i < len; i++) {
    diff |= (ea[i % Math.max(ea.length, 1)] ?? 0) ^
      (eb[i % Math.max(eb.length, 1)] ?? 0);
  }
  return diff === 0 && ea.length === eb.length;
}

// Super-admin only (package / Hillary-only Admin Center decision).
// Live v6 also accepted "admin"; on 2027-01-01 user_roles held exactly one
// super_admin row and zero admin rows, so this tightening locks nobody out.
export function isSuperAdmin(roles: string[]): boolean {
  return roles.some((r) => r === "super_admin");
}

export interface RateRow {
  hit_count: number | null;
  window_start: string | null;
}

export interface RateDecision {
  allowed: boolean;
  hits: number;
  expired: boolean;
  windowStartIso: string;
}

// Same arithmetic as live v6 consumeAttempt: fixed window from first hit,
// attempts 1..5 allowed, 6th+ within 15 minutes denied without writing
// (so denied attempts do not extend the window).
export function decideRateLimit(
  existing: RateRow | null,
  nowMs: number,
): RateDecision {
  const windowStart = existing?.window_start
    ? new Date(existing.window_start).getTime()
    : 0;
  const expired = !existing || !Number.isFinite(windowStart) ||
    nowMs - windowStart >= RATE_LIMIT_WINDOW_MS;
  const hits = expired ? 1 : Number(existing.hit_count || 0) + 1;
  return {
    allowed: hits <= RATE_LIMIT_MAX,
    hits,
    expired,
    windowStartIso: expired
      ? new Date(nowMs).toISOString()
      : (existing.window_start as string),
  };
}

export interface VerifyDeps {
  // True when SUPABASE_URL / SUPABASE_ANON_KEY / SUPABASE_SERVICE_ROLE_KEY set.
  isConfigured: () => boolean;
  // Resolve the caller's user id from the Authorization header, else null.
  getUserId: (authorization: string) => Promise<string | null>;
  // Role names for the user. Must throw on lookup error (fail closed).
  getRoles: (userId: string) => Promise<string[]>;
  // Function secret by name, "" when unset.
  getSecret: (name: string) => string;
  // Record one attempt; must throw on storage error (fail closed).
  consumeAttempt: (userId: string, type: PinType) => Promise<{ allowed: boolean }>;
  // Clear the attempt counter after a correct PIN. Best effort.
  clearAttempts: (userId: string, type: PinType) => Promise<void>;
}

export async function handleVerifyAdminPin(
  req: Request,
  deps: VerifyDeps,
): Promise<Response> {
  if (req.method === "OPTIONS") {
    return new Response(null, { headers: corsHeaders(req) });
  }
  if (req.method !== "POST") {
    return jsonResponse(req, { error: "Method not allowed" }, 405);
  }

  try {
    const authorization = req.headers.get("Authorization") || "";
    if (!authorization.startsWith("Bearer ")) {
      return jsonResponse(req, { error: "Unauthorized" }, 401);
    }
    if (!deps.isConfigured()) {
      return jsonResponse(req, { error: "Server configuration error" }, 500);
    }

    const userId = await deps.getUserId(authorization);
    if (!userId) return jsonResponse(req, { error: "Unauthorized" }, 401);

    let roles: string[];
    try {
      roles = await deps.getRoles(userId);
    } catch {
      return jsonResponse(
        req,
        { error: "Could not verify administrator role" },
        500,
      );
    }
    if (!isSuperAdmin(roles)) {
      return jsonResponse(req, { error: "Forbidden" }, 403);
    }

    let body: Record<string, unknown>;
    try {
      body = await req.json();
    } catch {
      return jsonResponse(req, { error: "Invalid JSON" }, 400);
    }
    const pin = typeof body.pin === "string" ? body.pin : "";
    const type = typeof body.type === "string" ? body.type : "";
    if (
      (type !== "access" && type !== "action") ||
      pin.length < 4 || pin.length > 128
    ) {
      return jsonResponse(req, { valid: false }, 400);
    }

    // Fail closed BEFORE consuming a rate-limit attempt (live v6 consumed
    // first, so a missing secret burned attempts and could mask the
    // misconfiguration behind a 429). No literal/fallback PIN, ever.
    const expected = deps.getSecret(secretNameForType(type));
    if (!expected) {
      return jsonResponse(
        req,
        { error: "Admin PIN is not configured on the server" },
        500,
      );
    }

    const limit = await deps.consumeAttempt(userId, type);
    if (!limit.allowed) {
      return jsonResponse(req, {
        error: "Too many PIN attempts. Try again in 15 minutes.",
        valid: false,
      }, 429);
    }

    const valid = timingSafeEqual(pin, expected);
    if (valid) {
      try {
        await deps.clearAttempts(userId, type);
      } catch {
        // Best effort, as in live v6: a failed clear must not deny a
        // correct PIN; the window expires on its own.
      }
    }
    // Live contract is {valid}; success mirrors it for package-era callers.
    return jsonResponse(req, { valid, success: valid });
  } catch (error) {
    console.error(
      "[verify-admin-pin] request failed:",
      error instanceof Error ? error.message : "unknown error",
    );
    return jsonResponse(req, { error: "Internal server error" }, 500);
  }
}
