# Banterlore Music Distribution Audit

**Date:** 23 December 2026  
**Working branch:** `feature/music-distribution-hardening-20261223`  
**Scope:** Artist music catalogue, full-song and music-video uploads, publication/moderation, coin unlocks, R2 storage, and the music-specific Admin Artist Hub. The general Admin Center is intentionally outside this pass.

## Executive status

The music side is connected to the Banterlore Supabase project and Cloudflare R2. It has a working catalogue foundation, native WorkManager uploads, a web Publish Track flow, music-specific admin controls, and coin-unlock records.

It was not production-safe as found. The live database schema did not match both upload payloads, new songs defaulted to public/approved, the admin screen could not read pending songs, music-video uploads were not connected to the normal video feed, and the coin-unlock function had authorization/accounting defects.

The current catalogue snapshot before new uploads is:

- 3 registered releases; all 3 active and approved.
- 3 releases have audio; 0 have a registered music-video URL.
- All 3 have a paid-track price.
- 0 song unlock records and 0 music-video unlock records.
- 0 fingerprint scans recorded as processed.
- No music-specific royalty or external-DSP delivery records were found.

## Integration map

- Android app Supabase URL points to project `yjninmwqalgwkqbqythw`.
- Native uploads use WorkManager and the `r2-storage` Edge Function.
- The web Publish Track interface uses the native upload bridge in the Android WebView; the bridge now uses the same resumable multipart uploader.
- Artist releases are stored in `posted_songs`.
- Music videos are represented in `user_posts` as official music-video feed items linked to their parent release.
- Music moderation is handled by the Music Artist Hub in the Admin bundle.
- `creator-upload-submit` is deployed, but artist music uploads use the dedicated R2/native release path rather than treating a music release as an ordinary creator post.

## Findings corrected in this pass

1. **Schema mismatch:** Android sent `artist`, while the live table uses `artist_name`. The video uploader also wrote `video_url`, which did not exist. The native payload now uses `artist_name`, and `posted_songs.video_url` has been added.
2. **Unsafe publication defaults:** new songs defaulted to active/approved. Defaults are now inactive/pending, and a database trigger forces artist-created releases into pending review. Artists cannot set publication status themselves.
3. **Admin review visibility:** the Admin Artist Hub lacked a policy to read inactive/pending releases. Admin-only read/update/delete policies now allow moderation without exposing pending releases publicly.
4. **Music-video feed integration:** a music-video release now creates a linked `user_posts` video item with official-music-video tags. Admin approval/hold synchronizes publication state; deleting the release cascades the feed item and unlock record.
5. **Unlock accounting and access checks:** the coin-unlock function now checks active/approved releases, supports music videos attached to artist releases, uses the correct profile IDs for coin transactions, and rechecks unlock state after locking the viewer wallet to prevent concurrent double charges. Anonymous execution has been revoked.
6. **Admin action reliability:** approve, hold, delete, and artist badge actions now inspect database/function errors rather than treating settled promises as success. The Admin Artist Hub now loads full-audio, video, and moderation fields.
7. **Deletion cleanup:** `delete-post` now fetches `video_url` when deleting a music release, so the video object is included in R2 cleanup.
8. **Upload limits and validation:** audio is now capped at 250 MiB, music video at 1 GiB, and music cover images at 25 MiB. The R2 signing service enforces music MIME allowlists, validates declared size, signs direct PUT content length, and checks actual object size/type after multipart completion. Invalid multipart objects are deleted.
9. **Resumable Android uploads:** the Android web bridge now uses the resumable multipart uploader rather than a single PUT. Native full-song and music-video uploads use the same server-enforced limits.
10. **Audit trail:** `music_distribution_audit` records new submissions, approvals, holds, re-submissions, and deletions. It is readable only by platform admins.

## Deployed backend changes

- Applied migrations:
  - `music_distribution_upload_security`
  - `music_admin_pending_release_visibility`
  - `music_web_upload_moderation_compat`
  - `music_video_feed_integration`
- `r2-storage`: active version 28, JWT verification enabled.
- `delete-post`: active version 9, JWT verification enabled.
- `creator-upload-submit`: active version 15, JWT verification enabled.

## Remaining high-priority risks and scope gaps

### 1. Paid-master URL protection is not complete

Music files currently use the public `app-assets` R2 bucket/custom domain. The database exposes `audio_url` and `full_audio_url` for approved releases, and the unlock function returns the media URL. A user can therefore fetch a paid full master directly without completing a coin unlock. The coin ledger can record a purchase, but the public object URL does not enforce that purchase.

A private R2 music bucket, private master upload keys, entitlement-checked short-lived download URLs, and playback/cache integration are still required before paid-track access can be described as secure. Existing paid releases should be migrated only as part of that coordinated change.

### 2. Cloudflare account hardening

The connected Cloudflare account reports two-factor authentication disabled. Enable 2FA on the account and review account-member/API-token permissions. This pass did not change account authentication settings.

### 3. External distribution is not implemented

No Spotify, Apple Music, YouTube Music, or other DSP delivery integration was found. Apple Music artist IDs, YouTube channel IDs, ISRC fields, and fingerprint-status fields are metadata only; they do not constitute a distributor delivery pipeline. There are no active delivery receipts, DSP track IDs, takedown workflows, or music royalty settlement records.

### 4. Rights/fingerprinting

The schema contains fingerprint-related fields, but no active automated fingerprint/rights-scanning pipeline was found. New uploads should not be treated as rights-cleared solely because the fields exist.

### 5. Browser-only large uploads

The Android WebView path uses native multipart upload. A standalone desktop browser still uses the browser R2 PUT path rather than the native resumable bridge; very large browser uploads are less resilient to interrupted connections.

## Verification limits

- Production migrations applied successfully.
- Deployed Edge Function versions and JWT settings were checked.
- Database columns, triggers, RLS policies, and unlock-function grants were rechecked after deployment.
- No Android build or Android test was run, in keeping with the current testing instruction.
- The code changes are on the dedicated feature branch and have not been merged into the testing branch.
