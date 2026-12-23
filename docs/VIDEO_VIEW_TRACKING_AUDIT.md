# Banterlore Native — Video View Tracking Audit

Updated: 2026-12-24
Repository: `hillarycreatives-maker/banterlore-native`
Destination: `testing/banterlore-final-test-20261223`

## Current production behavior (read-only inspection)

### `record_video_view` RPC

- SECURITY DEFINER with an empty search path.
- Currently executable by `anon` and `authenticated`.
- Derives the viewer from `auth.uid()`; ignores any client-supplied viewer identity.
- Resolves owners from `user_posts` and `posted_songs`, canonicalizes profile IDs to auth IDs, excludes self-views, and derives active boost attribution server-side.
- Deduplicates the same viewer/device and content for 60 seconds.
- Caps recorded watch time to 1,800 seconds per viewer/content in a rolling hour.
- **Does not enforce a 30-second minimum in SQL.** It accepts any positive client-supplied `p_watch_seconds`.
- Does not resolve `streams` records, so `content_type = 'stream'` cannot be recorded through this RPC.

### `record_video_view_event` RPC

- SECURITY DEFINER with an empty search path.
- Not executable by `anon` or `authenticated`; intended for trusted server-side callers.
- Requires non-null viewer and owner IDs, excludes self-views, enforces at least 30 seconds, deduplicates for 30 minutes, and inserts into `video_view_events`.
- Does not currently derive boost attribution.
- `video_view_events` has owner-scoped SELECT access and no client INSERT policy.

### Deployed `track-video-view` Edge Function

- Deployed version: **v1**, JWT verification enabled.
- It requires an authenticated caller and enforces 30 seconds in the function.
- It resolves owners for posts, songs and movies, then calls the private `record_video_view_event` RPC.
- It did not support streams and its source file was missing from the repository.

## Destination source changes

1. Restored `supabase/functions/track-video-view/index.ts` from the deployed v1 function so the repository can reproduce it.
2. Extended the source function to resolve stream owners from `streams.user_id`, normalize `live`/`live_stream` to `stream`, and apply viewer-scoped visibility checks for posts and songs.
3. The source function uses the caller JWT for RLS-aware reads and the service role only for trusted owner normalization and the private event RPC.
4. The Android WebView bundle no longer attempts a direct INSERT into `video_view_events` if the RPC fails. It logs the failure instead.
5. The client retains the existing boost-aware `record_video_view` RPC path for compatibility with the currently deployed backend. The new Edge Function source has **not** been deployed.

## Remaining blockers

- The production `record_video_view` RPC still trusts client-supplied watch seconds and does not enforce the 30-second minimum itself.
- Because the RPC remains executable by authenticated/anonymous callers, a malicious caller can bypass the Edge Function's 30-second check.
- No server-issued playback session or signed heartbeat proves that the reported watch duration reflects real playback.
- Live-stream views are not yet recorded through the production client RPC. The restored Edge Function supports streams in source, but v1 is still deployed and the client is not switched to it.
- The Edge Function's service-only event path does not currently attach boost attribution.
- The ordinary `record_post_view` path also relies on client-side meaningful-exposure timing; its RPC handles identity, self-view exclusion, deduplication and server-derived boost attribution, but not proof of actual exposure.

## Safe status

- Source restoration and client fallback removal: **integrated in repository**.
- Deno validation: **passed** in all-functions workflow run #23 (run ID `51452959615`) at commit `8842b5fbf010aebde479c2f462933f7637b85340`; no Edge Function files changed afterward.
- Production RPC/migration changes: **not performed**.
- Edge Function deployment: **not performed**.
- Device playback and live-stream verification: **pending**.

Do not claim monetizable view anti-fraud is complete until a tested server-side threshold/authorization path prevents direct RPC bypass and playback duration spoofing.
