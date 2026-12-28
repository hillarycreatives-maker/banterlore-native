# Banterlore Native — Edge Function Source/Deployment Parity

Updated: 2026-12-24
Repository: `hillarycreatives-maker/banterlore-native`
Destination: `testing/banterlore-final-test-20261223`

This register compares the current production Edge Function inventory with repository source. Production was inspected read-only. **No Edge Function was deployed or changed in production during this audit.**

| Function | Live version | JWT verification | Repository source status | Notes |
|---|---:|---|---|---|
| `send-notification` | 4 | false | Exact match | Existing internal authorization remains in function logic. |
| `delete-post` | 11 | true | Source hardened; not deployed | Added retry-safe R2/private-master cleanup, linked music-video deletion, partial-failure reporting and ownership checks. Deno validation pending. |
| `r2-storage` | 30 | true | Exact match | Existing R2 signing/storage endpoint. |
| `chat-attachment-url` | 5 | false | Effectively exact | Only a trailing-content difference was observed. |
| `badge-system-health` | 11 | true | Source fixed; not deployed | Fixed malformed base64url replacement used by Play Integrity credential health validation. |
| `notification-push-dispatch` | 2 | false | Source differs; not deployed | Source deletes FCM tokens only for explicit `UNREGISTERED`, not `INVALID_ARGUMENT`; production still runs v2. |
| `badge-identity-storage` | 6 | true | Source type fix; not deployed | Copies digest bytes into an ArrayBuffer-compatible buffer for Web Crypto type safety. |
| `badge-checkout` | 6 | true | Exact match | No source/deployment difference found. |
| `verify-coin-payment` | 2 | false | Effectively exact | Difference was comment/formatting only. |
| `verify-admin-pin` | 5 | true | Source restored from live | Function source was absent from the repository and has now been restored. |
| `paystack-badge-webhook` | 18 | false | Exact match | No source/deployment difference found. |
| `badge-subscription-manage` | 3 | true | Exact match | No source/deployment difference found. |
| `invite-win-attribution` | 2 | false | Exact match, security blocker remains | Client-supplied inviter/device identifiers are not backed by signed server-issued proof or attestation. |
| `track-video-view` | 1 | true | Source restored and enhanced; not deployed | Source was absent. Restored, added stream resolution, caller-scoped visibility checks and server-side 30-second check. Live v1 does not include those additions. |
| `agora-token` | 4 | false | Effectively exact | Only a trailing-content difference was observed. |
| `creator-upload-submit` | 15 | true | Source differs; not deployed | Added soundtrack-embedded handling and explicit R2 client narrowing. Production remains v15. |

## Source-only function

- `dispatch-notification-outbox`: repository source exists, but no deployed function with this slug was found. The current production cron still invokes `notification-push-dispatch` every minute.

## Important deployment blockers

1. `delete-post` source improvements are not deployed. Production remains v11.
2. `notification-push-dispatch` token-cleanup correction is not deployed. Production remains v2.
3. `creator-upload-submit` source correction is not deployed. Production remains v15.
4. `badge-system-health` source regex correction is not deployed. Production remains v11.
5. `track-video-view` stream support and visibility checks are source-only. Production remains v1.
6. `invite-win-attribution` still lacks signed server-issued install proof; do not treat client-supplied identifiers as verified attribution.
7. The outbox dispatcher source is not deployed or scheduled.

## Validation status

- Deno all-functions check: **passed** in workflow run #23 (run ID `51452959615`) at commit `8842b5fbf010aebde479c2f462933f7637b85340`. No Edge Function source files changed after that commit; later destination commits were Android/Kotlin/tests/docs only.
- Runtime tests against staging: blocked because no Supabase development branch is currently available.
- Production deployment: not performed.
