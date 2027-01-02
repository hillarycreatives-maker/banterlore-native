# BanterLore native smoke checklist (internal testing, pre-production)

Build under test: ______  versionCode: ______  device/Android: ______
Tester: ______  Date: ______  Result: PASS / FAIL (circle)

Rule: Muse/coordinator pushes to GitHub `main` → Play **internal testing**
only → Hillary manually upgrades to production. No tags.

## A. Size / asset strip proof
- [ ] AAB/APK download size dropped by roughly 80+ MiB vs previous internal build; record sizes: before ______ after ______
- [ ] `git ls-files | grep -E 'assets/aistudio/|\.tmp\.webp$'` returns nothing on the built commit
- [ ] App installs fresh (uninstall first) and launches to feed without missing-asset/blank screens
- [ ] AI Studio / Music AI tab opens and renders (chunk kept, reference media gone)
- [ ] Live gifts, live emojis/GIF picker render (media folder intact, `.tmp.webp` removal invisible)
- [ ] Offline screen (`offline.html`) shows in airplane mode, recovers when back online

## B. Core flows
- [ ] Sign in (existing account) + sign out + sign back in; account switch if used
- [ ] Onboarding for a new disposable account completes once and does not reappear
- [ ] Feed scrolls, video plays with audio, mute/volume respected after visiting Profile/Search/Chat and returning
- [ ] Post detail, comments, like/save/share work
- [ ] Direct messages open, send text + image; group chat opens
- [ ] Profile + Menu + Dashboard open; verification badge + Invite & Win visible as expected
- [ ] Search returns people/posts; notifications list opens; push arrives on a test action
- [ ] Upload a short video and a photo post; progress completes, post appears
- [ ] Live: start solo live (camera/mic permission prompt), end live; join a live as viewer, send a gift/emoji
- [ ] Music: open a song, play/pause, unlock flow if applicable

## C. Money (KES via Paystack — display currency may differ)
- [ ] Buy Coins opens hosted Paystack page (not dead inline frame); payment methods tappable
- [ ] Small KES smoke purchase (e.g. KES 5) completes; coins credited exactly once
- [ ] Replay/refresh of the same payment does NOT credit twice
- [ ] Badge purchase page opens hosted checkout; cancel returns cleanly
- [ ] Wallet/transactions show the purchase with correct amount/currency
- [ ] Invite & Win monthly leaderboard is **published** before production promotion (popup announces KSh 50,000 in monthly Top 5 referral rewards; minimum 5 counted invites to qualify)

## D. Permissions & privacy
- [ ] Camera/mic prompts appear only when using camera/live; denying doesn't crash
- [ ] Notifications prompt (Android 13+) appears; denying doesn't break app
- [ ] Contacts: onboarding contact-sync prompt explains why; granting shows matched contacts/recommendations; denying/skipping continues onboarding; revoking in system settings stops matching
- [ ] Menu → Privacy Policy opens and renders full text; contact email `privacy@banterlore.app` visible
- [ ] Menu → Delete Account opens; **disposable account only:** confirm deletion, verify sign-out, account/profile/posts gone, cannot sign back in
- [ ] Web: `https://banterlore.app/privacy` and `https://banterlore.app/delete-account` load signed-out
- [ ] Play Console: privacy policy URL + account deletion URL set; Data Safety declares Contacts (and other collected data) matching the policy

## E. Regression / release hygiene
- [ ] Deep link `https://banterlore.app/...` opens the app to the right screen
- [ ] App update from previous internal build keeps user signed in and data intact
- [ ] No crash on cold start, resume after long background, rotation, low-storage device
- [ ] Admin Center opens for super admin only; non-admin cannot reach it
- [ ] Workflow run published to **internal testing only**; production track untouched
- [ ] Ruleset re-enabled after any landing window; `main` HEAD recorded: ______

## Sign-off
- [ ] All A–E pass, or failures logged with screenshots kept OUT of the repo
- [ ] Hillary decision: promote internal → production manually / hold (reason: ______)
