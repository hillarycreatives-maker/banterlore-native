# BanterLore Invite & Win and Verification Operations

This document describes the replacement referral competition and paid verification system on `feature/banterlore-creator-studio-20261223`.

## Invite & Win

- One global campaign runs for 60 days after an administrator publishes it.
- An invitee counts only after a genuine Play Store install attribution is verified and the new user completes registration in BanterLore.
- Each inviter needs at least five credited registrations to qualify for the leaderboard and prizes.
- The KSh 50,000 prize pool is allocated as KSh 18,000, KSh 13,000, KSh 9,000, KSh 5,000 and KSh 5,000 for ranks one through five.
- Tied positions share the combined prize value of the occupied rank slots.
- The app share link is `https://banterlore.app/join?ref=<inviter-user-id>`. The web join route forwards browser visitors to Google Play with the referral value in the Play Install Referrer.
- Direct links opened by an already-installed app are stored as pending registration context only; they are not misrepresented as a fresh Play Store install.
- Install attribution is protected by Play Integrity verification, Google Play install/click timestamps, a hashed device identifier, one-device attribution rules and registration checks. The Edge Function stores a keyed HMAC of the gateway-provided client IP (never the raw IP) and assigns a manual-review risk flag when multiple installations share the same IP hash. Shared networks are not automatically rejected.
- Referral credit is granted only after the invitee registers. Admins can hold, reject or restore eligible attributions before finalization.
- Campaigns are not launched automatically. The current first campaign remains a draft until an administrator publishes it from Admin Center.
- After the 60-day end time, the scheduled expiry job completes published or paused campaigns. Admins resolve all held referrals, finalize the winners once, then approve payouts and record actual payment references. Finalization writes `finalized_at`; referral decisions and paid prize records are locked afterwards. Resuming a paused campaign preserves its original start and end dates.

## Verification badge purchases

- The same verified badge is used for both plans.
- Permanent verification costs KSh 500 and is capped at 500 permanent purchases.
- Monthly verification is enabled at KSh 200 per month in the live pricing configuration. Card checkout uses Paystack recurring billing; M-Pesa renewal is manual.
- Card-based monthly subscriptions use Paystack recurring billing. M-Pesa monthly subscriptions are manual and expose renewal during the final five days of the paid period.
- Users can cancel card auto-renewal while the subscription is active or past due. The paid period remains active until its end.
- Initial and recurring successful Paystack transactions are verified server-side before entitlements are granted. The subscription-created event only links the subscription record; it does not activate a badge or complete identity review. Recurring payment webhooks are idempotent, so a retried invoice event cannot extend the paid period twice, and each payment is recorded in the user's payment history.
- Payments that cannot be fulfilled, including exhausted permanent inventory or an invalid/missing order, are sent through Paystack's refund API and recorded in the admin refund ledger. Pending or failed refunds remain visible to administrators, block another purchase by that user until resolved and continue to reserve permanent inventory. Duplicate-charge refunds do not change the original paid order.

## Identity and private document storage

- Date of birth is written through the authenticated private-profile RPC; direct client updates to DOB and device/verification metadata are blocked by the profile guard; trusted server-side flows use the private RPCs.
- Identity documents are uploaded to the private EU Cloudflare R2 bucket `banterlore-private-identity`.
- The bucket's public managed domain is disabled and it has no custom public domains. Browser CORS is limited to BanterLore web/native origins and signed upload/download methods. Upload and download access uses short-lived signed URLs.
- Administrators open identity documents from the new Invite & Win / Verification panel. The private storage function checks admin authorization before signing an admin download.
- Payment-name mismatches require an administrator's documented manual identity confirmation before badge activation.
- Authenticated clients can read only the billing fields needed by their account screens. Paystack authorization codes, subscription/customer tokens, internal metadata and transaction IDs remain server-side.

## Permanent Creator Onboarding and monetization

- The 30-day Creator Onboarding period starts only when a permanent badge is activated, not while a paid purchase is still waiting for identity approval.
- The creator submits originality, watermark-free and AI-content declarations. AI-generated submissions cannot be submitted for the assessment.
- An administrator can complete the assessment only after the 30-day period has ended and the required declarations are valid.
- Monetization eligibility requires an active permanent badge, completed Creator Onboarding, at least 100,000 organic views in 90 days, 5,000 followers and 50 subscribers in 30 days.
- The monetizable-view counter excludes boosted views and repeated views inside the same 30-minute viewer/content window.

## Admin Center

The **Invite & Win** tab and **Badge Sales** tab provide:
- campaign publishing, pause/resume, expiry/finalization and winner payout recording;
- referral integrity review and restoration before finalization;
- identity application review and private ID-document access;
- monthly price configuration and checkout enablement;
- creator onboarding assessment;
- supervised permanent-badge handle-change approval;
- purchase, subscription, payment-history and refund ledgers;
- a Badge Sales integration-health check for Play Integrity configuration, Paystack API credential validity and live access to the private EU R2 bucket.

The legacy invitation progress bar, coin reward controls, old invite modal and legacy invite RPCs have been retired. The old device ledger remains read-inaccessible for historical preservation; the new system does not write to it.

## Required Edge Function configuration

The admin integration-health panel never exposes secret values. It obtains a Google OAuth access token using the Play Integrity service-account key (credential validity, not proof that Play Integrity API access is enabled), validates the Paystack secret with a read-only bank-directory API request, and performs an authenticated `HeadBucket` request against the private EU R2 bucket using the configured S3 credentials. The Paystack dashboard webhook URL and Google Play API permissions still require provider-console confirmation.

- `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON`: raw service-account JSON used by the Invite & Win Play Integrity verifier.
- `GOOGLE_PLAY_CLOUD_PROJECT_NUMBER`: optional; shared by the Invite & Win verifier and health check. The app and edge function default to project number `542482104553`.
- `GOOGLE_PLAY_PACKAGE_NAME`: optional; defaults to `com.banterlore.app`.
- Enable the Google Play Integrity API for that Cloud project and grant the service account permission to decode integrity tokens for package `com.banterlore.app`. The health panel checks service-account JSON shape and project-number presence, not Google-side API permissions.
- `PAYSTACK_SECRET_KEY`: used by checkout, subscription management, webhook verification and refunds.
- Configure the Paystack dashboard webhook URL as `https://yjninmwqalgwkqbqythw.supabase.co/functions/v1/paystack-badge-webhook` so charge, subscription and recurring invoice events reach the deployed verifier.
- `R2_ACCESS_KEY_ID` and `R2_SECRET_ACCESS_KEY`: scoped credentials for the private R2 bucket.
- `R2_IDENTITY_ENDPOINT` or `R2_ACCOUNT_ID`: the endpoint must use the EU jurisdiction host `https://<account-id>.eu.r2.cloudflarestorage.com`.
- `R2_IDENTITY_BUCKET`: optional; defaults to `banterlore-private-identity`. Do not point identity storage at a general media bucket.
- Scope `R2_ACCESS_KEY_ID` and `R2_SECRET_ACCESS_KEY` to this private bucket with the object permissions needed for signed upload, read, head and delete operations.

Do not put any of these secrets in the Android app, web bundle, repository, logs or admin UI.

## Release and verification boundary

Database migrations and Edge Function deployments for this scope have been applied. The Android build and Android tests have intentionally not been run; the repository's existing rule requires explicit authorization before running them.
