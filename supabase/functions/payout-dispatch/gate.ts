// Payout dispatch gate logic (pure, unit-tested). Money must never move
// pre-approval or while the dispatch gate is OFF. This module decides;
// index.ts only wires it to the service-only claim RPC. There is
// deliberately no provider API call here: the provider contract/webhook
// must be verified first, and until then dispatch refuses (501) instead
// of guessing an endpoint and risking a real transfer.
export interface DispatchRequest {
  withdrawalId?: unknown;
  idempotencyKey?: unknown;
}

export type DispatchDecision =
  | { ok: true; withdrawalId: string; idempotencyKey: string }
  | { ok: false; status: number; error: string };

const UUID_RE =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function validateDispatchRequest(body: DispatchRequest): DispatchDecision {
  const withdrawalId = typeof body.withdrawalId === "string"
    ? body.withdrawalId.trim() : "";
  const idempotencyKey = typeof body.idempotencyKey === "string"
    ? body.idempotencyKey.trim() : "";
  if (!UUID_RE.test(withdrawalId)) {
    return { ok: false, status: 400, error: "withdrawalId (uuid) required" };
  }
  if (!UUID_RE.test(idempotencyKey)) {
    return { ok: false, status: 400, error: "idempotencyKey (uuid) required" };
  }
  return { ok: true, withdrawalId, idempotencyKey };
}

/** Provider dispatch is allowed only when explicitly configured. */
export function providerConfigured(env: Record<string, string | undefined>): boolean {
  return Boolean(env.PAYOUT_PROVIDER_URL?.trim() &&
    env.PAYOUT_PROVIDER_SECRET?.trim());
}
