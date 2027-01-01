-- Manual/staging checks for Stops 2-5. Run in local staging ONLY, never production blindly.
-- 1. Currency snapshot shape
select public.get_currency_display_config('KE')->>'currency_code' as ke_currency; -- expect KES
select public.get_currency_display_config('US')->>'currency_code' as us_currency; -- expect USD
select public.bl_convert_kes_display(13100, 'USD') as usd_display; -- expect 100.00 at rate 131
select public.bl_convert_kes_display(500, 'KES') as kes_display;   -- expect 500.00
-- 2. Policy defaults
select username_cooldown_days, display_name_cooldown_days, country_cooldown_days,
       account_transfer_enabled, account_transfer_cooling_days
from public.identity_policy_settings; -- expect 30 / 14 / 90 / false / 7
-- 3. Backfill: no completed user lacks timestamp
select count(*) as completed_without_timestamp from public.profiles
where onboarding_completed and onboarding_completed_at is null; -- expect 0
-- 4. Transfer flag off: request_account_transfer must raise 'not enabled'
-- 5. As a test user: complete_onboarding twice -> second returns already_completed=true
-- 6. As a test user: update_own_profile_settings('{"display_name":""}') -> protected-field error
-- 7. Monthly badge test user: username change -> locked error; display name change -> success
-- 8. Username change twice inside 30d -> cooldown error with next-allowed date
