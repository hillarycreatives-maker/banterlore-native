# Security policy and public-repository checklist

## Reporting a vulnerability

Do not open a public issue containing credentials, personal data, exploit details, or production identifiers. Contact the repository maintainers privately and include the affected path, impact, and a safe reproduction.

## Security model

This repository contains client application source and public Firebase/Supabase client configuration. Public client code and client keys must be treated as observable by every user. Security must be enforced by Supabase RLS, Edge Functions, Cloudflare access controls, Firebase rules/App Check, and provider-side restrictions—not by hiding values in the APK or web bundle.

Never commit Supabase service-role or secret API keys, Cloudflare API tokens/R2 secret keys, Paystack secret keys, Agora App Certificates, Firebase service-account private keys, Android upload keystores/passwords, GitHub tokens, or production credentials.

Use Supabase Edge Function Secrets, GitHub Actions Secrets, and provider secret stores. Client publishable/anonymous keys are not server credentials and must only be used with correctly enforced authorization policies.

## Required repository-owner actions before declaring the public repository safe

These controls require GitHub or cloud-console owner permissions and cannot be completed through a source commit alone:

1. Enable GitHub secret scanning, push protection, and dependency alerts. Review all historical secret-scanning findings, not only the current default branch.
2. Protect `main`: require pull requests and at least one independent approval; require status checks; dismiss stale approvals; require conversation resolution; block force pushes and branch deletion; restrict direct pushes.
3. Protect release tags matching `v*` and configure the GitHub `production` environment with required reviewers and deployment branch/tag restrictions.
4. Store `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`, and `PLAY_SERVICE_ACCOUNT_JSON` as GitHub Actions **Secrets**, not Variables. Limit who can edit workflows and environment secrets.
5. In Google Cloud Console, restrict the Firebase API key to required APIs and exact web referrers / Android package name and signing-certificate fingerprints. Keep Firebase Security Rules restrictive and enforce App Check for supported services. The Firebase API key in the client is an identifier, not a server password; hiding it is not a security control.
6. Review Supabase Auth, RLS policies, Storage policies, Edge Function secrets, and database grants in the production project. Never expose the service-role key to the client.
7. Review Cloudflare R2 bucket policy, CORS, token scope, and lifecycle cleanup; rotate any credential ever found in Git history or logs.
8. Review Paystack, Agora, Firebase service accounts, and Android signing credentials in their provider consoles. Rotate any credential that was ever committed or exposed.

## Hardening changes on this branch

- Removed tracked Kotlin compiler error logs and local patch scripts from the current tree; ignored their paths going forward.
- Removed the tracked empty `.env` file and ignored local environment files.
- Changed the Play release workflow to read signing and Play Store credentials from GitHub Actions Secrets.
- Restricted `agora-token` publisher tokens to the owner of an active BanterLore stream. Together guest publisher tokens are denied until guest invitations have a server-verifiable grant; client Realtime broadcasts alone are not authorization.
- Restricted `admin-mobile-api` to `admin` and `super_admin`. A `finance_admin` role receives only a read-only finance snapshot (payout records and finance totals); it cannot use platform moderation, verification, account-management, or livestream actions.

## Production rollout status (2026-12-29)

- The repository is currently **public**. Public visibility was confirmed through the connected GitHub repository listing.
- Security PR #24 was merged to `main` (merge commit `ebce63b50b1a099c961719f4c7e6bd045ab8d27d`).
- Production Supabase `admin-mobile-api` is deployed as version 13 with JWT verification enabled; its deployed source matches `main`.
- Production Supabase `agora-token` is deployed as version 5; its deployed source matches `main`. Platform JWT verification remains disabled because viewer token access is public, while publisher requests validate caller identity and active-stream ownership inside the function.
- Production database migrations `20261229121212`, `20261229121306`, `20261229121415`, and `20261229134500` were applied and recorded. They remove client execution grants from internal trigger/event-trigger functions, restrict role probing, and close direct notification/mute-helper RPCs.
- Database verification confirms no client EXECUTE grant remains on trigger/event-trigger functions or the internal notification/mute helpers addressed by those migrations.
- The tracked `.env` in the inspected pre-hardening main revision was empty (one newline); it did not contain key/value entries. The current default branch no longer contains that file.
- Added a full-history Gitleaks workflow on pushes, pull requests, manual dispatch, and a daily schedule. It checks out the full Git history. Its first successful run is still required before recording the historical secret scan as passed.
- The Supabase Security Advisor warnings are now 30 public-callable and 106 authenticated-callable SECURITY DEFINER functions. The remaining public-callable functions are retained only where reviewed behavior intentionally supports public profile/feed/view access or RLS helper execution; authenticated warnings include app RPCs with in-function user/admin checks. They are not all vulnerabilities, but should continue to be reviewed as the API evolves.

## Limitations and verification status

- Removing a file in a new commit does not erase its prior Git history. The previously tracked `.env` was empty in the inspected revisions, but the complete repository history and all historical blobs still require an independent secret scan.
- Public application source and compiled web bundles can be copied. Keep proprietary algorithms and privileged operations on authenticated server-side services; minification/obfuscation is not access control.
- Firebase client configuration is public by design and must be restricted at the provider level.
- Branch protection, GitHub secret scanning/push protection, environment reviewers, provider-side key restrictions, and production RLS settings require owner-console configuration and must be verified there.
- The reviewed Edge Functions and database security migrations listed above are deployed. Host/viewer/guest behavior still needs controlled integration testing before re-enabling Together guest publishing; guest publisher access remains fail-closed.
- Do not treat this checklist as a security certification until the owner actions above are completed and verified.
