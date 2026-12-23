# Banterlore Music Distribution Audit

**Date:** 23 December 2026  
**Working branch:** `feature/music-distribution-hardening-20261223`  
**Scope:** Artist music catalogue, full-song and music-video uploads, private media delivery, moderation, coin unlocks, R2 storage, and the music-specific Admin Artist Hub. The general Admin Center redesign remains outside this pass.

## Executive status

The internal Banterlore music distribution path is connected to Supabase and Cloudflare R2. Full masters use the private `banterlore-music-private` bucket; public previews and cover artwork remain on the public asset bucket. The deployed R2 signing endpoint checks artist ownership, administrator access, or a recorded unlock before issuing a five-minute signed media URL.

The live catalogue currently contains three releases. Two have protected full masters and public previews. One is preview-only. No music-video releases or paid unlock records currently exist.

## Live report

| Metric | Live value |
|---|---:|
| Registered releases | 3 |
| Approved/live releases | 3 |
| Pending / held / rejected releases | 0 / 0 / 0 |
| Releases with private full masters | 2 |
| Database rows with unprotected full-master URLs | 0 |
| Preview-only releases | 1 |
| Releases with a music video | 0 |
| Music-video feed posts | 0 |
| Song unlock records | 0 |
| Music-video unlock records | 0 |
| Fingerprint/rights scan events | 0 |
| Distribution audit rows | 3 |

The three audit rows are initial baseline records, not evidence of three later moderation actions.

### Release exceptions

- **Naipenda Kenya:** approved; private full master verified; public 30-second preview present.
- **Nakupenda:** approved; private full master verified; public 30-second preview present.
- **Spirit Box:** approved; preview-only; no full master. It is currently priced at one coin, so a paid full-track unlock cannot succeed until a master is uploaded or the release's access/price model is deliberately changed.

The private bucket contains three full-master objects for the two database releases. One object is an unreferenced duplicate of the Naipenda Kenya FLAC master (matching ETag and size); it remains private and was retained rather than deleted.

## Integration map

- Android app Supabase URL points to project `yjninmwqalgwkqbqythw`.
- Public previews and covers use the public `app-assets` bucket.
- Protected full masters use `banterlore-music-private`; it has no custom domain and its managed public domain is disabled.
- Private-bucket CORS allows the Banterlore app/WebView origins for GET, HEAD, PUT and POST and exposes range/ETag headers needed for playback and multipart transfer.
- The web Publish Track flow writes full masters under `audio-uploads/{userId}/artist-tracks/...`; its public preview remains a separate `artist-previews/...` object.
- Native upload code uses the private music path families under `media-uploads/songs/masters/{userId}/...` and `media-uploads/songs/videos/{userId}/...`. These native paths are implemented, but there are currently no live video master objects to demonstrate a completed video upload.
- Android WebView uploads use the native multipart bridge. Standalone desktop-browser uploads still use a single signed PUT.
- After a successful coin unlock, the web playback helper calls `r2-storage` for a fresh entitlement-checked signed URL. The URL lifetime is five minutes.
- Music-video feed rows are linked to their release and use the same private-media authorization path.
- The music-specific Admin Artist Hub supports artist verification, release review/approval/hold/deletion, protected audio/video preview, paid/free labels, on-hold filtering, and public-master warnings. Artist-claim removal cleans release and standalone-video media before resetting the claim.

## Security corrections completed in this continuation

1. **Live function drift corrected:** the repository already contained private-music routing and signed-download logic, but the live `r2-storage` function was still on an older version. Deployed version 30 with JWT verification enabled.
2. **Deletion path checked:** deployed `delete-post` is version 11 with private-bucket routing and linked-video dependency cleanup for protected music objects.
3. **Unlock identity compatibility fixed:** the unlock RPC stores ledger rows against profile IDs. The signing endpoint and both audio/video feed-state queries now resolve and check profile ID as well as auth user ID, avoiding a false locked state or a denied signed URL after a successful charge.\n4. **Legacy public masters removed:** three old public master objects were found in `app-assets`. Each had a matching private copy (matching ETag and size). The three public objects were deleted and their `assets.buzzbee.company` CDN URLs were purged. The private copies remain intact. The unrelated public cover image was retained.
5. **Public catalogue RLS tightened:** public reads now independently require `is_active = true`, `moderation_status = 'approved'`, and a non-empty audio URL. Owner and admin access remains covered by their own policies.
6. **Song visibility helper hardened:** `can_view_song(text)` now runs as SECURITY INVOKER instead of SECURITY DEFINER. Anonymous visibility was checked: all three approved releases remain visible, and a nonexistent ID returns false. The helper no longer appears in the music-specific SECURITY DEFINER advisor findings.
7. **Unlock/report RPC permissions reviewed:** `unlock_music_with_coins` remains authenticated-only and SECURITY DEFINER for its wallet/ledger transaction. `get_music_distribution_admin_report()` remains SECURITY DEFINER but explicitly rejects callers who are not platform admins. These two advisor warnings are intentional privilege-boundary warnings and should remain under review.
8. **Private delivery verified:** the private bucket contains the two masters referenced by release rows plus one duplicate private master. The public bucket no longer contains those three master objects.
9. **Signed playback endpoint deployed:** `sign-music-download` is available in live `r2-storage` v30. It resolves both auth-user and profile IDs when checking unlock ledgers, which store profile IDs, so an already-paid customer can obtain a fresh URL after reload. It checks owner/admin/unlock entitlement and signs private media for five minutes.

## Moderation, unlocks and reporting

- New artist releases are forced inactive/pending by the database-side moderation protections; creators cannot approve their own releases by setting `is_active`.
- Admin-only read/update/delete policies permit review of pending releases.
- The unlock RPC is transactional and handles wallet locking, existing entitlements, and artist/app share accounting.
- The admin-only `get_music_distribution_admin_report()` RPC reports release states, video states, private/unprotected master references, unlock totals, and recent audit events. Linked video posts are audited separately from their parent audio releases.
- The report RPC exists in production, but the current Admin Artist Hub bundle does not yet render a dedicated visual distribution-report panel. This remains a music-side Admin Center UI task; the current report is available through the backend RPC and this audit.

## Remaining music-side work

1. **Resolve the preview-only paid release:** upload a protected full master for Spirit Box or explicitly change its price/access model. No pricing change was made automatically.
2. **Create previews for uploads without a source preview:** the current publish flow preserves an existing distributor preview where available. A user-supplied master without a source preview does not yet have a verified server-side 30-second preview-generation pipeline.
3. **Music-video upload verification:** code paths and authorization are present, but the live project has zero music-video posts/masters. A real upload, moderation and signed-playback round trip remains unverified.
4. **Visual music report panel:** add the existing admin-only report to the music-specific Admin Artist Hub, including release/video counts, unlocks, audit activity, and private/unprotected master checks.
5. **External DSP distribution:** no active Spotify, Apple Music, YouTube Music, or other distributor delivery integration was found. Apple Music artist IDs, YouTube channel IDs and ISRC metadata are not delivery receipts or a DSP delivery pipeline.
6. **Rights/fingerprinting:** fingerprint-related fields exist, but no active automated rights/fingerprint scanning pipeline was found. An uploaded file must not be treated as rights-cleared merely because metadata fields exist.
7. **Desktop-browser resumability:** Android WebView uploads use multipart/resumable transfer; the standalone desktop-browser fallback still uses a single signed PUT.
8. **Cloudflare account hardening:** the prior audit reported two-factor authentication disabled on the connected Cloudflare account. Recheck and enable 2FA, then review account-member and API-token permissions.

## Deployed backend status

| Function | Live version | JWT verification |
|---|---:|---|
| `r2-storage` | 30 | Enabled |
| `delete-post` | 11 | Enabled |
| `creator-upload-submit` | 15 | Enabled |

Applied music migrations now include:

- `music_distribution_upload_security`
- `music_admin_pending_release_visibility`
- `music_web_upload_moderation_compat`
- `music_video_feed_integration`
- `music_distribution_private_masters_admin_report`
- `music_distribution_report_linked_video_fix`
- `music_video_audit_linked_releases`
- `music_video_delete_integrity`
- `music_distribution_public_approval_policy`
- `music_can_view_song_invoker`
- `music_can_view_song_invoker_auth_guard`

## Verification limits

- Production migrations applied successfully.
- Private R2 bucket configuration, CORS, private master objects, public legacy master removal, and CDN purge were checked.
- Deployed Edge Function versions and JWT settings were checked.
- Database columns, triggers, RLS policies, unlock-function grants, the admin report function, and anonymous song visibility were checked.
- No Android build or Android test was run, in keeping with the current testing instruction.
- Changes remain on the dedicated feature branch and have not been merged into the testing branch.
