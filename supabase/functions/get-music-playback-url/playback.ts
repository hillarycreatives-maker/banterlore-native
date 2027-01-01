// Pure playback decision logic (unit-tested in playback_test.ts).
// A signed URL to the full object cannot cap duration, so locked access
// is only ever signed against the separate <=60s preview rendition.
export const PREVIEW_MAX_SECONDS = 60;
export const PREVIEW_TTL_SECONDS = 120;
export const FULL_TTL_SECONDS = 600;

export interface Authorization {
  access?: string;
  reason?: string;
  requires_unlock?: boolean;
  unlock_cost_coins?: number | null;
  preview_ready?: boolean;
  preview_seconds?: number;
  is_unlocked?: boolean;
  owner_access?: boolean;
}
export interface TrackAssets {
  preview_bucket?: string | null;
  preview_storage_path?: string | null;
  preview_duration_seconds?: number | null;
  full_bucket?: string | null;
  full_storage_path?: string | null;
  full_audio_url?: string | null;
}
export type PlaybackDecision =
  | { ok: true; kind: "preview" | "full"; bucket: string; path: string;
      ttlSeconds: number; previewSeconds: number | null;
      requiresUnlock: boolean; unlockCostCoins: number | null }
  | { ok: false; status: number; error: string;
      requiresUnlock?: boolean; unlockCostCoins?: number | null };

export function parsePrivateUrl(
  value: string | null | undefined,
): { bucket: string; path: string } | null {
  if (!value || !value.startsWith("private://")) return null;
  const rest = value.slice("private://".length);
  const slash = rest.indexOf("/");
  if (slash <= 0 || slash === rest.length - 1) return null;
  const bucket = rest.slice(0, slash);
  const path = rest.slice(slash + 1);
  if (path.includes("..") || path.startsWith("/")) return null;
  return { bucket, path };
}

export function decidePlayback(
  auth: Authorization | null,
  track: TrackAssets | null,
): PlaybackDecision {
  if (!auth || auth.access === "denied" || !track) {
    return { ok: false, status: 404, error: "track_not_available" };
  }
  if (auth.access === "full") {
    const parsed = parsePrivateUrl(track.full_audio_url);
    const bucket = track.full_storage_path
      ? (track.full_bucket || "music-full")
      : parsed?.bucket;
    const path = track.full_storage_path || parsed?.path;
    if (!bucket || !path) {
      return { ok: false, status: 409, error: "full_asset_not_ready" };
    }
    return { ok: true, kind: "full", bucket, path,
      ttlSeconds: FULL_TTL_SECONDS, previewSeconds: null,
      requiresUnlock: false, unlockCostCoins: auth.unlock_cost_coins ?? null };
  }
  if (auth.access === "preview") {
    const dur = track.preview_duration_seconds;
    // Fail closed: no verified <=60s rendition => no URL at all. Never
    // sign the full object and rely on a client timer.
    if (!track.preview_storage_path || dur == null ||
        !(dur > 0) || dur > PREVIEW_MAX_SECONDS) {
      return { ok: false, status: 409, error: "preview_not_ready",
        requiresUnlock: true, unlockCostCoins: auth.unlock_cost_coins ?? null };
    }
    return { ok: true, kind: "preview",
      bucket: track.preview_bucket || "music-previews",
      path: track.preview_storage_path, ttlSeconds: PREVIEW_TTL_SECONDS,
      previewSeconds: Math.min(PREVIEW_MAX_SECONDS, dur),
      requiresUnlock: true, unlockCostCoins: auth.unlock_cost_coins ?? null };
  }
  return { ok: false, status: 403, error: "playback_denied" };
}
