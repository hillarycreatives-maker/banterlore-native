# Banterlore Repair Register

Updated: 2026-12-23

This register tracks repository-side repair work. A status of **implemented, unverified** means code was changed but automated validation has not yet passed; it must not be treated as complete.

## Social interactions and group discovery

| Area | Finding / change | Status |
|---|---|---|
| Feed likes | Repository operations previously swallowed failed insert/delete responses and returned no persistence outcome. Like/unlike now returns a Boolean and checks the write response. | Implemented, unverified |
| Feed reposts | Repost/unrepost previously swallowed failed writes; song fallback could mask persistence failure. Operations now return a Boolean and check deletion results. | Implemented, unverified |
| Feed comment-sheet actions | Optimistic like/repost state now rolls back and displays an error when persistence fails. | Implemented, unverified |
| Search like/repost | Existing Search handlers already use result-aware repository operations and restore optimistic state on failure. | Inspected |
| Comment persistence | Shared comment sheet validates non-empty input, prevents duplicate submission, adds optimistic feedback, persists through the repository, removes optimistic state and restores text on failure, and increments count only after success. | Inspected |
| Public group discovery | Recommendation query and ranker require explicitly public and not private groups; ranking uses canonicalized mutual-friend membership and recent activity. | Inspected |
| Recommendation explanation | Copy corrected to say “mutual friends” rather than the broader and inaccurate “people you follow.” | Implemented, unverified |
| Regression tests | Added unit tests for mutual-friend weighting, reason text, and alias/blank-ID canonicalization. | Added, not run |

## Outstanding validation and scope

- Run the Android unit test suite and assemble the debug variant; resolve any compilation or test failures.
- Audit every comment surface across the native app and any bundled web surfaces to confirm consistent shared comment UI and behavior.
- Audit profile-related and social interaction call sites beyond Feed and Search, including failure rollback and authentication handling.
- Confirm private and non-public groups are excluded in every discovery query, not only the ranking path.
- Review CI on the associated draft pull request before marking this work complete.

## Safety

No production database mutation, migration, deployment, or pull request merge was performed as part of this work.
