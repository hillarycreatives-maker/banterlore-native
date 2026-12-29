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

## Limitations and verification status

- Removing a file in a new commit does not erase its prior Git history. The previously tracked `.env` was empty in the inspected revisions, but the complete repository history and all historical blobs still require an independent secret scan.
- Public application source and compiled web bundles can be copied. Keep proprietary algorithms and privileged operations on authenticated server-side services; minification/obfuscation is not access control.
- Firebase client configuration is public by design and must be restricted at the provider level.
- Branch protection, GitHub secret scanning/push protection, environment reviewers, provider-side key restrictions, and production RLS settings require owner-console configuration and must be verified there.
- No production Edge Function or database migration is deployed by these source changes. Deploy the reviewed Edge Function through the controlled release process and test host/viewer/guest behavior before re-enabling Together guest publishing.
- Do not treat this checklist as a security certification until the owner actions above are completed and verified.
