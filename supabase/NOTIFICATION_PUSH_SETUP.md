# BanterLore push-notification outbox setup

The native Android app already registers Firebase Cloud Messaging tokens and can display data-only FCM messages while it is in the background. The outbox closes the gap between database-created Notification Center rows and background pushes.

## Deploy the dispatcher

Deploy both notification functions to the same Supabase project used by BanterLore. Deploy the updated `send-notification` first so successful direct pushes are marked and are not sent a second time by the outbox:

```bash
supabase functions deploy send-notification --project-ref yjninmwqalgwkqbqythw
supabase functions deploy dispatch-notification-outbox --project-ref yjninmwqalgwkqbqythw
```

The project must already have the `FCM_SERVICE_ACCOUNT_JSON` Edge Function secret used by `send-notification`.

## Configure the internal dispatch secret

Generate a long random secret locally (for example, run `openssl rand -hex 32`). Use the exact same value in Supabase Vault and as the Edge Function secret. Do not put it in the Android app, website bundle, or Git repository.

In the Supabase SQL Editor, replace the placeholder and run:

```sql
select vault.create_secret(
  'PASTE_A_LONG_RANDOM_SECRET_HERE',
  'push_dispatch_secret',
  'Internal authentication for BanterLore notification push dispatch'
);

select vault.create_secret(
  'PASTE_YOUR_SUPABASE_ANON_OR_PUBLISHABLE_KEY_HERE',
  'supabase_anon_key',
  'Public API key used by pg_net when invoking the Edge Function'
);
```

If a secret with this name already exists, update or replace that Vault secret rather than creating several copies.

Then set the Edge Function secret to the same random value (the publishable/anon key is stored only in Vault and is not an Edge Function secret):

```bash
supabase secrets set PUSH_DISPATCH_SECRET='PASTE_THE_SAME_SECRET_HERE' --project-ref yjninmwqalgwkqbqythw
```

## Apply the migration

Apply `supabase/migrations/20261222_unified_notification_push_outbox.sql` after deploying the function and configuring the secret. The migration adds an outbox trigger and a 30-second retry schedule. The database signs each dispatcher request with HMAC using the Vault secret; the secret itself is never sent in the HTTP headers. Each new `user_notifications` row remains the source of truth for the in-app Notification Center; the dispatcher sends its FCM push and records successful delivery.

The existing `send-notification` function still sends its immediate FCM push. It now records successful recipients in `user_notifications.push_dispatched_at`; the outbox sends only notifications that did not already receive a confirmed push.

## Verify

1. Confirm the `banterlore-notification-push-dispatch` job exists in Supabase Cron.
2. Create a test notification for a second account with an Android device registered.
3. Confirm the row appears in `user_notifications` and the device receives the push.
4. Repeat with the app in the background and with its screen off.
5. Check `push_notification_outbox` for `sent`, `skipped_no_token`, or retry/error states.

Android notification permission must be granted and the device must have Google Play Services/FCM connectivity. Android force-stop and some manufacturer battery restrictions can still prevent delivery until the user opens the app again.
