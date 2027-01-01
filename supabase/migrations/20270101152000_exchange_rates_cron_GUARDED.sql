-- GUARDED, DO NOT APPLY BLINDLY. Prepared 2027-01-01, not applied.
-- Daily exchange-rate auto-refresh schedule.
-- Prerequisites (Hillary/Muse at deploy time, secrets never in git/chat):
--   1. Edge Function exchange-rates-refresh deployed.
--   2. Function secret RATES_REFRESH_SECRET set in Supabase (random, long).
--   3. Same secret stored in Vault as 'rates_refresh_secret'.
--   4. pg_cron + pg_net extensions enabled (pg_cron already runs 5 jobs
--      per audit; confirm pg_net).
-- Fill the project URL, then apply. Schedule: daily 06:15 UTC (provider
-- open.er-api.com updates daily; admin adjustment applies any time on top).

begin;

do $$
begin
  if not exists (select 1 from pg_extension where extname = 'pg_cron') then
    raise exception 'pg_cron extension not enabled';
  end if;
  if not exists (select 1 from pg_extension where extname = 'pg_net') then
    raise exception 'pg_net extension not enabled; enable it or use an external scheduler';
  end if;
end $$;

-- Replace <PROJECT_REF> before applying; placeholder fails closed in cron
-- job creation only if left (URL will simply 404 at run time, so check!).
select cron.schedule(
  'banterlore-exchange-rates-refresh',
  '15 6 * * *',
  $cron$
  select net.http_post(
    url := 'https://<PROJECT_REF>.supabase.co/functions/v1/exchange-rates-refresh',
    headers := jsonb_build_object(
      'Content-Type', 'application/json',
      'x-cron-secret', (select decrypted_secret from vault.decrypted_secrets
                         where name = 'rates_refresh_secret')),
    body := '{}'::jsonb);
  $cron$
);

commit;
