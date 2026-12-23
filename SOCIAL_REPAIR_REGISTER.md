# Social Repair Register

Updated: 2026-12-23

Status labels distinguish implementation from verification. Implemented changes remain unverified until Android CI passes.

## Findings and changes

| Area | Finding / action | Status |
|---|---|---|
| Feed likes | Repository method previously swallowed failed insert/delete responses. It now returns a Boolean based on the PostgREST write result. | Implemented; CI pending |
| Feed reposts | Repository method previously swallowed failed writes. It now reports insert/delete outcomes and checks song fallback persistence. | Implemented; CI pending |
| Feed comment-sheet actions | Optimistic like/repost state now rolls back and shows feedback when persistence fails. | Implemented; CI pending |
| Search likes/reposts | Existing Search handlers already use result-aware operations and restore optimistic state on failure. | Inspected |
| Comment creation | Shared comment sheet prevents empty/duplicate submissions, uses optimistic feedback, restores the draft and removes optimistic content on failure, and increments count only after persistence succeeds. | Inspected |
| Group discovery | Public recommendation path requires explicit public and not private flags; ranking uses canonicalized mutual-friend membership and recent activity. | Inspected |
| Recommendation copy | Changed the reason text to “mutual friends” to accurately describe the affinity signal. | Implemented; CI pending |
| Regression tests | Added tests for mutual-friend weighting, explanation text, and alias/blank-ID de-duplication. | Added; CI pending |

## Remaining verification

- Android unit tests and debug APK assembly must pass in CI.
- Complete app-wide audit of comment surfaces and shared UI behavior.
- Complete profile/social interaction audit across all app surfaces, including failure rollback and auth handling.
- Verify private/non-public groups are excluded by every discovery query.

No production database mutations, deployment, or PR merge were performed.
