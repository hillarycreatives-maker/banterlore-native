# Banterlore Music Distribution Audit

**Date:** 23 December 2026  
**Working branch:** `feature/music-distribution-hardening-20261223`  
**Scope:** Artist music catalogue, full-song and music-video uploads, private media delivery, moderation, coin unlocks, R2 storage, and the music-specific Admin Artist Hub. The general Admin Center is intentionally outside this pass.

## Executive status

The internal Banterlore music distribution path is connected to Supabase and Cloudflare R2. Native and Android-WebView uploads now store full masters privately, and playback requests short-lived signed URLs after an authenticated unlock/ownership check.

The current catalogue report is:

| Metric | Current |
|---|---:|
| Registered releases | 3 |
| Approved/live releases | 3 |
| Pending / held / rejected releases | 0 / 0 / 0 |
| Full masters in private R2 | 2 |
| Unprotected full masters | 0 |
| Preview-only releases | 1 |
| Releases with a music video | 0 |
| Music-video feed posts | 0 |
| Song unlock records | 0 |
| Music-video unlock records | 0 |
| Processed fingerprint scans | 0 |
| Distribution audit baseline rows | 3 |

Two existing full masters were verified as objects in the private R2 bucket. The remaining release, **Spirit Box**, has a public preview but no full master; it is currently priced as a paid release, so it cannot be unlocked until a full master is uploaded or its pricing is changed.

## Integration map

- Android app Supabase URL points to project `yjninmwqalgwkqbqythw`.
- Public previews and covers remain in the public `app-assets` bucket.
- Protected masters use `banterlore-music-private`, which has no custom domain and no enabled managed public domain.
- Private-bucket CORS allows the Banterlore app/WebView origins for GET, HEAD and PUT; it exposes the headers required for resumable transfer and playback caching.
- Native uploads use WorkManager and R2 multipart upload:
  - Full audio: `media-uploads/songs/masters/{userId}/...`
  - Music video: `media-uploads/songs/videos/{userId}/...`
  - Covers: public cover path.
- The web Publish Track flow stores full masters under `audio-uploads/{userId}/artist-tracks/...` (private) and previews under `artist-previews/...` (public).
- The Android WebView upload bridge now uses the native resumable multipart uploader. Standalone desktop-browser uploads still use a single signed PUT.
- Public preview URLs are distinct from private full-master keys. The Songs feed no longer treats a private key as a preview.
- After a successful coin unlock, the app calls `r2-storage` for an entitlement-checked, five-minute signed playback URL. Already-unlocked songs and videos can request a fresh URL after reload.
- Music-video releases create linked `user_posts` video items. Approval/hold state is synchronized from the parent release.
- The music-specific Admin Artist Hub handles release approval, holds, deletion, artist verification, and private audio/video preview.

## Findings corrected in this pass

1. **Schema mismatch:** Android sent `artist`, while the live table uses `artist_name`. The video uploader also wrote `video_url`, which did not exist. The native payload now uses `artist_name`, and `posted_songs.video_url` exists.
2. **Unsafe publication defaults:** new songs defaulted to active/approved. New artist releases are now forced inactive/pending; artists cannot set publication status themselves.
3. **Admin review visibility:** admin-only read/update/delete policies allow moderators to review pending releases without exposing them publicly.
4. **Music-video feed integration:** a video release creates a linked official-music-video feed item. Admin approval/hold synchronizes publication state; deleting the release cascades the feed item and unlock record.
5. **Private master enforcement:** full-song and official music-video masters use the private bucket. The unlock RPC checks active/approved state and private-key presence; the signed-URL endpoint checks owner/admin/unlock entitlement before signing.
6. **Unlock accounting:** audio unlock is 1 coin (0.7 artist / 0.3 app); video unlock is 4 coins (3 artist / 1 app). The function uses the correct profile IDs for coin transactions, locks the viewer wallet before checking existing entitlements, and prevents concurrent double charges. Anonymous execution is revoked.
7. **Playback integration:** the web app now requests temporary signed URLs after unlock. It handles already-unlocked media after reload, uses the signed URL for video playback, and avoids attempting to play private keys as public previews.
8. **Admin preview and status:** the Music Artist Hub can preview protected audio and video through authorized signed URLs. It distinguishes pending, approved and held releases, shows paid/free pricing, marks video attachments, and warns if a paid full-master URL is public.
9. **Deletion cleanup:** `delete-post` now reads `video_url`, understands `private://` keys, and deletes protected masters from the private bucket as well as public media from `app-assets`.
10. **Upload limits and validation:** audio is capped at 250 MiB, music video at 1 GiB, public artist previews at 20 MiB, and music cover images at 25 MiB. R2 signing enforces MIME allowlists and declared sizes; multipart completion checks actual object size/type and deletes invalid objects.
11. **Resumable Android uploads:** native and Android-WebView full-song/video uploads use multipart transfer. The desktop browser fallback remains a single signed PUT.
12. **Audit and reporting:** `music_distribution_audit` contains baseline entries for the three existing releases and records new moderation events. The admin-only `get_music_distribution_admin_report()` RPC reports songs, videos, unlocks, private/unprotected masters, and recent audit events.

## Current release exceptions

- **Naipenda Kenya:** approved; private full master verified; public preview present.
- **Nakupenda:** approved; private full master verified; public preview present.
- **Spirit Box:** approved; preview-only; no full master. It is priced as paid but cannot be unlocked until a full master is supplied or pricing is changed.

## Deployed backend changes

- Applied migrations:
  - `music_distribution_upload_security`
  - `music_admin_pending_release_visibility`
  - `music_web_upload_moderation_compat`
  - `music_video_feed_integration`
  - `music_distribution_private_masters_admin_report`
  - `music_distribution_report_linked_video_fix`
- `r2-storage`: active version 29, JWT verification enabled.
- `delete-post`: active version 10, JWT verification enabled.
- `creator-upload-submit`: active version 15, JWT verification enabled.

## Remaining music-side work

1. **Resolve the preview-only paid release:** upload a protected full master for Spirit Box or explicitly change its price/access model. No pricing change was made automatically.
2. **External DSP distribution:** no active Spotify, Apple Music, YouTube Music, or other distributor delivery integration was found. Apple Music artist IDs, YouTube channel IDs, and ISRC fields are metadata, not delivery receipts or a DSP pipeline.
3. **Rights/fingerprinting:** fingerprint-related fields exist, but no active automated rights/fingerprint scanning pipeline was found. Uploads should not be treated as rights-cleared solely because the fields exist.
4. **Cloudflare account hardening:** the connected Cloudflare account reports two-factor authentication disabled. Enable 2FA and review account-member/API-token permissions.
5. **Desktop-browser resumability:** the Android WebView path is multipart/resumable; the standalone desktop-browser path still uses a single PUT and is less resilient to interrupted large uploads.
6. **Visual report panel:** the admin-only report RPC and audit trail are in place. A dedicated visual report panel can be included in the broader Admin Center pass.

## Verification limits

- Production migrations applied successfully.
- Private R2 bucket configuration, CORS, and both existing private master objects were checked.
- Deployed Edge Function versions and JWT settings were checked.
- Database columns, triggers, RLS policies, unlock-function grants, and the admin report output were rechecked.
- No Android build or Android test was run, in keeping with the current testing instruction.
- The code changes are on the dedicated feature branch and have not been merged into the testing branch.
