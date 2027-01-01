// External aggregator gate: fail closed at every layer. No provider is
// chosen/contracted yet, so there is deliberately no adapter that could
// fake a "submitted" result.
export interface AggregatorConfig { enabled?: boolean; provider?: string | null }
export type AggregatorDecision =
  | { ok: false; status: number; error: string }
  | { ok: true; provider: string };

export function decideAggregator(
  config: AggregatorConfig | null,
  adapterSecretPresent: boolean,
  submissionStatus: string | null,
): AggregatorDecision {
  if (!config?.enabled || !config.provider) {
    return { ok: false, status: 503, error: "aggregator_not_configured" };
  }
  if (!adapterSecretPresent) {
    return { ok: false, status: 503, error: "aggregator_adapter_not_configured" };
  }
  if (submissionStatus !== "approved") {
    return { ok: false, status: 409, error: "submission_not_approved" };
  }
  // Even here index.ts has no provider adapter implemented, so it returns
  // aggregator_adapter_not_implemented rather than sending anything.
  return { ok: true, provider: config.provider };
}
