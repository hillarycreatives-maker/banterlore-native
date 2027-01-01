-- Behaviour checks against stub_schema.sql + 20270101150000. Local only.
-- Every check raises on failure; run_checks.py treats any error as FAIL.
-- Act as Hillary (super_admin).
select set_config('app.uid', 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', false);

do $$
declare v jsonb; v_err text;
begin
  -- Economy writer: update singleton, audit, share<=cost guard.
  v := public.admin_update_economy_settings(0.5, 90, 2, 1.4, null, null,
         'test economy update', true);
  assert (v -> 'settings' ->> 'song_unlock_cost_coins')::numeric = 2, 'economy cost';
  begin
    perform public.admin_update_economy_settings(null,null,1,5,null,null,'bad share test',true);
    raise exception 'share>cost not rejected';
  exception when sqlstate '22023' then null; end;

  -- Site writer: upsert works, secret-like key refused.
  perform public.admin_set_site_setting('invite_banner_text', '"Win KSh 50,000"'::jsonb);
  begin
    perform public.admin_set_site_setting('paystack_secret_key', '"x"'::jsonb);
    raise exception 'secret key not refused';
  exception when sqlstate '22023' then null; end;

  -- Gift writer: update price, insert new, unknown field rejected.
  v := public.admin_upsert_virtual_gift(
    (select id::text from public.virtual_gifts where name='Rose'),
    '{"price_coins": 5}'::jsonb, 'test gift price');
  assert (v -> 'gift' ->> 'price_coins')::numeric = 5, 'gift price update';
  v := public.admin_upsert_virtual_gift(null,
    '{"name":"Star","price_coins":50,"is_active":true}'::jsonb, 'test gift insert');
  assert v ->> 'gift_id' is not null, 'gift insert';
  begin
    perform public.admin_upsert_virtual_gift(null, '{"hacked":1}'::jsonb, 'x');
    raise exception 'unknown gift field not rejected';
  exception when sqlstate '22023' then null; end;

  -- Badge grant (monthly, admin-granted) + holders classification.
  perform public.admin_set_verification_badge(
    '55555555-5555-5555-5555-555555555555', true, 'monthly');
  v := public.admin_list_badge_holders();
  assert (v -> 'counts' ->> 'purchased')::int = 1, 'holders purchased=1';
  assert (v -> 'counts' ->> 'admin_granted')::int = 1, 'holders granted=1';
  assert (v -> 'counts' ->> 'legacy_unknown')::int = 1, 'holders legacy=1';
  assert (v -> 'counts' ->> 'monthly')::int = 1, 'holders monthly=1';
  assert (v -> 'counts' ->> 'permanent')::int = 1, 'holders permanent=1';
  -- Purchased badge cannot be revoked/overwritten here.
  begin
    perform public.admin_set_verification_badge(
      '88888888-8888-8888-8888-888888888888', false, 'verified');
    raise exception 'purchased revoke not blocked';
  exception when sqlstate '22023' then null; end;
  -- Revoke admin-granted works; second revoke is a no-op.
  perform public.admin_set_verification_badge(
    '55555555-5555-5555-5555-555555555555', false, 'none');
  v := public.admin_set_verification_badge(
    '55555555-5555-5555-5555-555555555555', false, 'none');
  assert (v ->> 'changed')::boolean = false, 'revoke idempotent';

  -- Song approval sets both flags.
  v := public.admin_set_song_status('22222222-2222-2222-2222-222222222222',
                                    'approve', 'test approve');
  assert (v ->> 'moderation_status') = 'approved'
     and (v ->> 'is_active')::boolean, 'song approve';

  -- Invite configure: decision defaults + prize-sum guard.
  v := public.admin_configure_invite_campaign(
    '33333333-3333-3333-3333-333333333333', 5, 50000,
    '[18000,13000,9000,5000,5000]'::jsonb, 60, 'decision defaults');
  assert (v ->> 'prizes_column_found')::boolean, 'invite prizes column';
  begin
    perform public.admin_configure_invite_campaign(
      '33333333-3333-3333-3333-333333333333', 5, 50000, '[1,2]'::jsonb, 60, 'bad sum');
    raise exception 'prize sum mismatch not rejected';
  exception when sqlstate '22023' then null; end;

  -- Payout queue masks destination, never exposes token.
  v := public.admin_list_payout_queue('pending');
  assert (v ->> 'total')::int = 2, 'payout queue total';
  assert v::text not like '%tok_secret%', 'payout token leaked';

  -- Approve -> processing (idempotent), reject -> cancelled (hold released).
  v := public.admin_review_payout('66666666-6666-6666-6666-666666666666',
         'approve', 'verified creator payout', true);
  assert (v ->> 'status') = 'processing', 'approve status';
  v := public.admin_review_payout('66666666-6666-6666-6666-666666666666',
         'approve', 'verified creator payout', true);
  assert (v ->> 'changed')::boolean = false, 'approve idempotent';
  v := public.admin_review_payout('77777777-7777-7777-7777-777777777777',
         'reject', 'insufficient documentation', true);
  assert (v ->> 'status') = 'cancelled', 'reject status';
  assert (select failure_reason from public.withdrawal_requests
          where id='77777777-7777-7777-7777-777777777777') like 'Admin rejected:%',
         'reject reason recorded';
  -- Approved (processing) cannot then be rejected.
  begin
    perform public.admin_review_payout('66666666-6666-6666-6666-666666666666',
      'reject', 'changed my mind here', true);
    raise exception 'reject-after-approve not blocked';
  exception when sqlstate '22023' then null; end;

  -- Rate adjustment: configured = reference * (1+adj/100).
  v := public.admin_adjust_exchange_rate('KES', 1.0, 'round KES adjustment', true);
  assert abs((v ->> 'configured_rate')::numeric - 130.020044 * 1.01) < 0.000001,
         'adjustment math';
end $$;

commit; -- new transaction so now() passes the adjustment's effective_at

-- Auto-refresh apply (service path): preserves +1% KES adjustment, rejects
-- >25% UGX jump, missing EUR keeps old rate.
do $$
declare v jsonb; v_kes numeric; v_adj numeric;
begin
  v := public.bl_apply_exchange_rate_refresh(
    '{"USD":1,"KES":129.0,"UGX":9000}'::jsonb, 'open.er-api.com', now());
  assert (v ->> 'updated')::int = 1, 'refresh updated KES only: ' || v::text;
  assert (v ->> 'rejected_jump')::int = 1, 'refresh rejected UGX jump';
  assert (v ->> 'missing')::int = 1, 'refresh missing EUR';
  select configured_rate, adjustment_percent into v_kes, v_adj
  from public.bl_exchange_rates where currency_code='KES'
  order by effective_at desc, created_at desc limit 1;
  assert v_adj = 1.0 and abs(v_kes - 129.0 * 1.01) < 0.000001,
         'refresh preserved admin adjustment: adj=' || coalesce(v_adj::text,'null')
         || ' configured=' || coalesce(v_kes::text,'null');
  assert (select rate_status from public.bl_currency_catalog
          where currency_code='UGX') = 'requires_review', 'UGX flagged review';
end $$;

-- stream_key: column grant revoked; owner RPC works, stranger blocked.
do $$
declare v text;
begin
  assert not has_column_privilege('anon', 'public.streams', 'stream_key', 'select'),
         'anon stream_key grant still present';
  assert not has_column_privilege('authenticated', 'public.streams', 'stream_key', 'select'),
         'authenticated stream_key grant still present';
  perform set_config('app.uid', '11111111-1111-1111-1111-111111111111', false);
  v := public.get_own_stream_key((select id::text from public.streams limit 1));
  assert v = 'secret-key-1', 'owner stream key';
  perform set_config('app.uid', '55555555-5555-5555-5555-555555555555', false);
  begin
    perform public.get_own_stream_key((select id::text from public.streams limit 1));
    raise exception 'stranger read stream key';
  exception when sqlstate '42501' then null; end;
end $$;

-- Super-admin gate: plain admin and normal user are refused everywhere.
do $$
declare v_uid text;
begin
  foreach v_uid in array array['bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb',
                               '55555555-5555-5555-5555-555555555555'] loop
    perform set_config('app.uid', v_uid, false);
    begin
      perform public.admin_list_badge_holders();
      raise exception 'non-super-admin % listed badge holders', v_uid;
    exception when sqlstate '42501' then null; end;
    begin
      perform public.admin_review_payout('66666666-6666-6666-6666-666666666666',
        'approve', 'should never pass', true);
      raise exception 'non-super-admin % reviewed payout', v_uid;
    exception when sqlstate '42501' then null; end;
    begin
      perform public.admin_update_economy_settings(1,null,null,null,null,null,
        'should never pass', true);
      raise exception 'non-super-admin % changed economy', v_uid;
    exception when sqlstate '42501' then null; end;
  end loop;
  -- Refresh RPC is not callable by authenticated clients.
  assert not has_function_privilege('authenticated',
    'public.bl_apply_exchange_rate_refresh(jsonb,text,timestamptz)', 'execute'),
    'authenticated can execute rate refresh';
  assert not has_function_privilege('anon',
    'public.admin_list_badge_holders(text,text,text,int,int)', 'execute'),
    'anon can execute badge holders';
end $$;

-- Missing-column fixes present.
do $$
begin
  assert exists (select 1 from information_schema.columns
    where table_schema='public' and table_name='coin_transactions' and column_name='status'),
    'coin_transactions.status missing';
  assert exists (select 1 from information_schema.columns
    where table_schema='public' and table_name='posted_songs' and column_name='shares_count'),
    'posted_songs.shares_count missing';
  assert (select count(*) from public.admin_audit_logs) >= 8, 'audit rows written';
end $$;

select 'ALL ADMIN CENTER CHECKS PASSED' as result;
