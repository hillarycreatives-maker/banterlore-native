-- BanterLore pre-prod backend tighten (2027-01-01)
-- Error-flood schema drift + missing compatibility objects, verified
-- against live logs (3h window): user_posts.title, streams.host_id/
-- updated_at/status/is_demo, live_streams/streams/profiles/post_views
-- permission denied, missing RPCs (get_seen_items_window,
-- sync_seen_items_batch, get_subscriber_count, invite progress),
-- missing relations (trending_searches, post_reactions, exchange_rates,
-- shop_*, gift_catalog, legal_documents, content_reports, social_links,
-- knowledge_articles, ai_history), fcm_tokens.device_info,
-- user_notifications.push_dispatched_at + push_notification_outbox embed,
-- music_tracks_public security-definer view, reset_artist_claim
-- text=uuid residual, Invite & Win rules fields/gating (no publish),
-- exchange-rates cron installed INACTIVE until Hillary sets secrets.
-- Idempotent. No secrets. Campaign stays draft.

begin;

-- ---------------------------------------------------------------- columns
alter table public.user_posts add column if not exists title text;

alter table public.streams add column if not exists updated_at timestamptz;
update public.streams set updated_at = coalesce(started_at, created_at, now())
 where updated_at is null;
alter table public.streams alter column updated_at set default now();
alter table public.streams alter column updated_at set not null;
alter table public.streams add column if not exists is_demo boolean not null default false;
alter table public.streams add column if not exists playback_url text;
do $$ begin
  if not exists (select 1 from information_schema.columns
                 where table_schema='public' and table_name='streams'
                   and column_name='host_id') then
    alter table public.streams
      add column host_id uuid generated always as (user_id) stored;
  end if;
  if not exists (select 1 from information_schema.columns
                 where table_schema='public' and table_name='streams'
                   and column_name='status') then
    alter table public.streams
      add column status text generated always as
        (case when coalesce(is_live,false) then 'live' else 'ended' end) stored;
  end if;
end $$;

create or replace function public.bl_touch_updated_at()
returns trigger language plpgsql set search_path = public, pg_temp as $$
begin new.updated_at := now(); return new; end $$;
revoke all on function public.bl_touch_updated_at() from public, anon, authenticated;
drop trigger if exists streams_touch_updated_at on public.streams;
create trigger streams_touch_updated_at before update on public.streams
  for each row execute function public.bl_touch_updated_at();

-- posted_songs / post_boosts / groups / blocked_users / stories /
-- custom_niches / sounds / characters drift (types.ts contract)
alter table public.posted_songs add column if not exists play_count bigint
  generated always as (plays_count) stored;
alter table public.posted_songs add column if not exists duration_seconds integer
  generated always as (duration) stored;
alter table public.posted_songs add column if not exists cover_url text
  generated always as (cover_art_url) stored;
alter table public.post_boosts add column if not exists goal text;
alter table public.post_boosts add column if not exists niche text;
alter table public.post_boosts add column if not exists budget_coins numeric
  generated always as (coins_spent) stored;
alter table public.post_boosts add column if not exists spent_coins numeric
  generated always as (coins_spent) stored;
alter table public.post_boosts add column if not exists views_gained bigint not null default 0;
alter table public.post_boosts add column if not exists followers_gained bigint not null default 0;
alter table public.post_boosts add column if not exists engagement_gained bigint not null default 0;
alter table public.post_boosts add column if not exists updated_at timestamptz not null default now();
alter table public.groups add column if not exists image_url text
  generated always as (avatar_url) stored;
alter table public.blocked_users add column if not exists id uuid not null default gen_random_uuid();
create unique index if not exists blocked_users_id_uidx on public.blocked_users(id);
alter table public.stories add column if not exists submitted_by uuid
  generated always as (author_id) stored;
alter table public.stories add column if not exists content text;
alter table public.stories add column if not exists status text not null default 'published';
alter table public.stories add column if not exists admin_notes text;
alter table public.stories add column if not exists audio_url text;
alter table public.stories add column if not exists display_order integer;
alter table public.stories add column if not exists specialization_tags text[] not null default '{}';
alter table public.stories add column if not exists tag text;
alter table public.stories add column if not exists unlock_count integer not null default 0;
alter table public.stories add column if not exists updated_at timestamptz not null default now();
alter table public.custom_niches add column if not exists is_approved boolean not null default false;
alter table public.custom_niches add column if not exists suggested_by uuid
  generated always as (created_by) stored;
alter table public.sounds add column if not exists use_count bigint not null default 0;
alter table public.sounds add column if not exists is_original boolean not null default false;
alter table public.sounds add column if not exists source_id text;
alter table public.sounds add column if not exists source_type text not null default 'catalogue';
alter table public.sounds add column if not exists user_id uuid
  generated always as (artist_user_id) stored;
alter table public.characters add column if not exists total_shares bigint not null default 0;

alter table public.fcm_tokens add column if not exists device_info text;
alter table public.fcm_tokens add column if not exists created_at timestamptz not null default now();
alter table public.user_notifications add column if not exists push_dispatched_at timestamptz;

-- ------------------------------------------------------- column grants
-- Safe columns only. Private columns stay ungranted: streams.stream_key,
-- profiles.phone_number/date_of_birth/fcm_token/device_hash/
-- verified_legal_name, post_views.ip_hash/device_id,
-- verification_badges.notes/revoke_reason/granted_by.
grant select (host_id, updated_at, status, is_demo, playback_url)
  on public.streams to anon, authenticated;
grant select (onboarding_completed, preferred_language)
  on public.profiles to anon, authenticated;
grant select (post_id, post_type, created_at, owner_id, is_boosted)
  on public.post_views to anon, authenticated;
grant select (meets_criteria) on public.verification_badges to anon, authenticated;
grant select (play_count, duration_seconds, cover_url)
  on public.posted_songs to anon, authenticated;

drop policy if exists post_views_select_public_counts on public.post_views;
create policy post_views_select_public_counts on public.post_views
  for select to anon, authenticated using (true);

-- RLS policy helpers must be executable by every role a policy applies
-- to, or anon reads of comments/reposts die with permission denied
-- (is_moderator_user flood). They only report the caller's own status.
grant execute on function public.has_banterlore_role(text[]) to anon;
grant execute on function public.is_moderator_user() to anon;
grant execute on function public.is_editor_user() to anon;
grant execute on function public.is_banterlore_owner(text) to anon;
grant execute on function public.is_comment_target_owner(jsonb) to anon;
grant execute on function public.is_story_owner(text) to anon;
grant execute on function public.is_group_admin(text) to anon;
grant execute on function public.bl_is_super_admin() to anon;

-- ------------------------------------------------------------------ views
-- live_streams: no stream_key (select * must work without leaking keys;
-- owners get keys via the existing owner RPC path, not this view).
drop view if exists public.live_streams;
create view public.live_streams with (security_invoker = true) as
  select id, user_id, host_id, title, description, status, is_live,
         started_at, ended_at, viewer_count, playback_url, thumbnail_url,
         room_type, room_status, together_slots, likes_count,
         welcome_message, is_demo, created_at, updated_at
    from public.streams;
revoke all on public.live_streams from public, anon, authenticated;
grant select on public.live_streams to anon, authenticated;
grant select, insert, update, delete on public.live_streams to service_role;

drop view if exists public.public_streams;
create view public.public_streams with (security_invoker = true) as
  select id, user_id, host_id, title, description, is_live, status,
         viewer_count, started_at, ended_at, thumbnail_url, playback_url,
         created_at, updated_at
    from public.streams;
revoke all on public.public_streams from public, anon, authenticated;
grant select on public.public_streams to anon, authenticated;
grant select, insert, update, delete on public.public_streams to service_role;

-- music_tracks_public: kill the security-definer view (advisor ERROR).
-- Invoker rights still work: posted_songs has public-read RLS for
-- approved/active rows and column grants for every view column;
-- platform_economy_settings is public-read.
alter view public.music_tracks_public set (security_invoker = true);
revoke insert, update, delete, truncate, references, trigger
  on public.music_tracks_public from anon, authenticated;

create or replace view public.post_reactions with (security_invoker = true) as
  select id, post_id, user_id, reaction_type, content_id, content_type,
         created_at
    from public.reactions;
revoke all on public.post_reactions from public, anon, authenticated;
grant select on public.post_reactions to anon, authenticated;
grant select, insert, update, delete on public.post_reactions to service_role;

-- exchange_rates compat view: rate_per_ksh = units of currency per 1 KES
-- (bl_exchange_rates stores units per 1 USD).
drop policy if exists bl_exchange_rates_read_anon on public.bl_exchange_rates;
create policy bl_exchange_rates_read_anon on public.bl_exchange_rates
  for select to anon using (is_active and effective_at <= now());
create or replace view public.exchange_rates with (security_invoker = true) as
  select r.id, r.currency_code,
         r.configured_rate / nullif(kes.configured_rate, 0) as rate_per_ksh,
         coalesce(r.source_updated_at, r.effective_at) as fetched_at
    from public.bl_exchange_rates r
    cross join lateral (
      select configured_rate from public.bl_exchange_rates
       where currency_code = 'KES' and is_active and effective_at <= now()
       order by effective_at desc limit 1) kes
   where r.is_active and r.effective_at <= now();
revoke all on public.exchange_rates from public, anon, authenticated;
grant select on public.exchange_rates to anon, authenticated;
grant select, insert, update, delete on public.exchange_rates to service_role;

-- --------------------------------------------------------- missing tables
create table if not exists public.trending_searches (
  id uuid primary key default gen_random_uuid(),
  term text not null,
  count bigint not null default 1,
  last_searched_at timestamptz not null default now());
create unique index if not exists trending_searches_term_uidx
  on public.trending_searches (lower(term));
alter table public.trending_searches enable row level security;
drop policy if exists trending_searches_select_public on public.trending_searches;
create policy trending_searches_select_public on public.trending_searches
  for select to anon, authenticated using (true);
revoke all on public.trending_searches from public, anon, authenticated;
grant select on public.trending_searches to anon, authenticated;
grant select, insert, update, delete on public.trending_searches to service_role;
insert into public.trending_searches (term, count)
  select tag, greatest(coalesce(usage_count,0),1) from public.hashtags
   where nullif(btrim(tag),'') is not null
  on conflict (lower(term)) do nothing;

create or replace function public.record_trending_search(p_term text)
returns void language plpgsql security definer
set search_path = public, pg_temp as $$
declare v_term text := lower(btrim(coalesce(p_term,'')));
begin
  if length(v_term) < 2 or length(v_term) > 80 then return; end if;
  insert into public.trending_searches(term, count, last_searched_at)
  values (v_term, 1, now())
  on conflict (lower(term)) do update
    set count = public.trending_searches.count + 1,
        last_searched_at = now();
end $$;
revoke all on function public.record_trending_search(text) from public;
grant execute on function public.record_trending_search(text)
  to anon, authenticated, service_role;

-- shop (funding counter only; no wallet credit anywhere here)
create table if not exists public.shop_products (
  id uuid primary key default gen_random_uuid(),
  name text not null, description text, category text,
  price_ksh numeric not null default 0 check (price_ksh >= 0),
  target_funding_ksh numeric not null default 0 check (target_funding_ksh >= 0),
  photos text[] not null default '{}', specifications jsonb,
  is_active boolean not null default true,
  sort_index integer not null default 0,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now());
create table if not exists public.shop_campaigns (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null, product_id uuid not null
    references public.shop_products(id) on delete cascade,
  video_post_id uuid, status text not null default 'active'
    check (status in ('active','finished','paused','cancelled')),
  funding_raised_ksh numeric not null default 0 check (funding_raised_ksh >= 0),
  target_funding_ksh numeric not null default 0 check (target_funding_ksh >= 0),
  started_at timestamptz not null default now(), finished_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now());
create table if not exists public.shop_ad_unlocks (
  id uuid primary key default gen_random_uuid(),
  campaign_id uuid not null references public.shop_campaigns(id) on delete cascade,
  user_id uuid, device_id text,
  unlocked_at timestamptz not null default now(),
  credited_at timestamptz);
create table if not exists public.shop_campaign_deletions (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null, campaign_id uuid,
  deleted_at timestamptz not null default now(),
  lockout_until timestamptz not null,
  required_feed_posts integer not null default 0,
  posts_made_since integer not null default 0,
  consecutive_count integer not null default 0,
  cleared boolean not null default false,
  created_at timestamptz not null default now());
alter table public.shop_products enable row level security;
alter table public.shop_campaigns enable row level security;
alter table public.shop_ad_unlocks enable row level security;
alter table public.shop_campaign_deletions enable row level security;
drop policy if exists shop_products_select_active on public.shop_products;
create policy shop_products_select_active on public.shop_products
  for select to anon, authenticated using (is_active or public.bl_is_super_admin());
drop policy if exists shop_products_admin_write on public.shop_products;
create policy shop_products_admin_write on public.shop_products
  for all to authenticated
  using (public.bl_is_super_admin()) with check (public.bl_is_super_admin());
drop policy if exists shop_campaigns_select_public on public.shop_campaigns;
create policy shop_campaigns_select_public on public.shop_campaigns
  for select to anon, authenticated using (true);
drop policy if exists shop_campaigns_insert_own on public.shop_campaigns;
create policy shop_campaigns_insert_own on public.shop_campaigns
  for insert to authenticated
  with check (user_id = auth.uid() and funding_raised_ksh = 0);
drop policy if exists shop_campaigns_update_own on public.shop_campaigns;
create policy shop_campaigns_update_own on public.shop_campaigns
  for update to authenticated
  using (user_id = auth.uid() or public.bl_is_super_admin())
  with check (user_id = auth.uid() or public.bl_is_super_admin());
drop policy if exists shop_campaigns_delete_own on public.shop_campaigns;
create policy shop_campaigns_delete_own on public.shop_campaigns
  for delete to authenticated
  using (user_id = auth.uid() or public.bl_is_super_admin());
drop policy if exists shop_ad_unlocks_select_own on public.shop_ad_unlocks;
create policy shop_ad_unlocks_select_own on public.shop_ad_unlocks
  for select to authenticated using (user_id = auth.uid());
drop policy if exists shop_ad_unlocks_insert_self on public.shop_ad_unlocks;
create policy shop_ad_unlocks_insert_self on public.shop_ad_unlocks
  for insert to anon, authenticated
  with check ((auth.uid() is not null and user_id = auth.uid())
              or (auth.uid() is null and user_id is null
                  and nullif(btrim(coalesce(device_id,'')),'') is not null));
drop policy if exists shop_campaign_deletions_select_own on public.shop_campaign_deletions;
create policy shop_campaign_deletions_select_own on public.shop_campaign_deletions
  for select to authenticated using (user_id = auth.uid());
revoke all on public.shop_products, public.shop_campaigns,
  public.shop_ad_unlocks, public.shop_campaign_deletions
  from public, anon, authenticated;
grant select on public.shop_products, public.shop_campaigns to anon, authenticated;
grant insert, update, delete on public.shop_products to authenticated;
grant insert (id, user_id, product_id, video_post_id, status,
              target_funding_ksh, started_at)
  on public.shop_campaigns to authenticated;
-- funding_raised_ksh is server-only: owners may edit presentation fields
grant update (video_post_id, status, target_funding_ksh, finished_at, updated_at)
  on public.shop_campaigns to authenticated;
grant delete on public.shop_campaigns to authenticated;
grant select, insert on public.shop_ad_unlocks to anon, authenticated;
grant select on public.shop_campaign_deletions to authenticated;
grant select, insert, update, delete on public.shop_products,
  public.shop_campaigns, public.shop_ad_unlocks,
  public.shop_campaign_deletions to service_role;

-- Ad-revenue credit: client amount is never trusted. Requires a fresh
-- uncredited unlock by the caller, caps each credit, never exceeds the
-- campaign target, marks the unlock credited (replay-safe).
create or replace function public.credit_shop_campaign_ad_revenue(
  _campaign_id uuid, _amount_ksh numeric)
returns table (funding_raised_ksh numeric, target_funding_ksh numeric,
               status text)
language plpgsql security definer set search_path = public, pg_temp as $$
declare v_unlock uuid; v_credit numeric;
begin
  if auth.uid() is null then
    raise exception 'Sign in required' using errcode = '42501';
  end if;
  select id into v_unlock from public.shop_ad_unlocks
   where campaign_id = _campaign_id and user_id = auth.uid()
     and credited_at is null
     and unlocked_at >= now() - interval '15 minutes'
   order by unlocked_at desc limit 1 for update;
  if v_unlock is null then
    raise exception 'No fresh ad unlock for this campaign'
      using errcode = '42501';
  end if;
  v_credit := least(greatest(coalesce(_amount_ksh,0),0), 10);
  update public.shop_ad_unlocks set credited_at = now() where id = v_unlock;
  return query
    update public.shop_campaigns c set
      funding_raised_ksh = least(c.funding_raised_ksh + v_credit,
                                 greatest(c.target_funding_ksh,
                                          c.funding_raised_ksh)),
      status = case when c.target_funding_ksh > 0
                     and c.funding_raised_ksh + v_credit
                         >= c.target_funding_ksh
                    then 'finished' else c.status end,
      finished_at = case when c.target_funding_ksh > 0
                     and c.funding_raised_ksh + v_credit
                         >= c.target_funding_ksh
                    then now() else c.finished_at end,
      updated_at = now()
     where c.id = _campaign_id and c.status = 'active'
    returning c.funding_raised_ksh, c.target_funding_ksh, c.status;
  if not found then
    raise exception 'Campaign not active' using errcode = 'P0002';
  end if;
end $$;
revoke all on function public.credit_shop_campaign_ad_revenue(uuid,numeric)
  from public, anon;
grant execute on function public.credit_shop_campaign_ad_revenue(uuid,numeric)
  to authenticated, service_role;

-- gift_catalog view over the live virtual_gifts catalog
create or replace view public.gift_catalog with (security_invoker = true) as
  select id, name, null::text as description, icon_name as emoji,
         coin_cost as price_coins, category, sort_order as display_order,
         is_active, created_at
    from public.virtual_gifts;
revoke all on public.gift_catalog from public, anon, authenticated;
grant select on public.gift_catalog to anon, authenticated;
grant select, insert, update, delete on public.gift_catalog to service_role;

create table if not exists public.legal_documents (
  id uuid primary key default gen_random_uuid(),
  doc_key text not null, title text not null, body text not null default '',
  version integer not null default 1,
  is_published boolean not null default false,
  display_order integer not null default 0,
  updated_by uuid, created_at timestamptz not null default now(),
  updated_at timestamptz not null default now());
create unique index if not exists legal_documents_key_uidx
  on public.legal_documents(doc_key);
create table if not exists public.knowledge_articles (
  id uuid primary key default gen_random_uuid(),
  slug text, title text not null, body text not null default '',
  category text not null default 'general',
  is_published boolean not null default false,
  display_order integer not null default 0, created_by uuid,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now());
create table if not exists public.content_reports (
  id uuid primary key default gen_random_uuid(),
  reporter_id uuid not null, content_id uuid not null,
  content_type text not null, reason text not null, description text,
  status text not null default 'pending'
    check (status in ('pending','reviewed','actioned','dismissed')),
  admin_notes text, reviewed_by uuid, reviewed_at timestamptz,
  created_at timestamptz not null default now());
create table if not exists public.social_links (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null, platform text not null, url text not null,
  created_at timestamptz not null default now());
create table if not exists public.ai_history (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null, generation_type text not null,
  title text not null default '', job_id text, preview_url text,
  metadata jsonb, created_at timestamptz not null default now());
alter table public.legal_documents enable row level security;
alter table public.knowledge_articles enable row level security;
alter table public.content_reports enable row level security;
alter table public.social_links enable row level security;
alter table public.ai_history enable row level security;
drop policy if exists legal_documents_select_published on public.legal_documents;
create policy legal_documents_select_published on public.legal_documents
  for select to anon, authenticated
  using (is_published or public.bl_is_super_admin());
drop policy if exists legal_documents_admin_write on public.legal_documents;
create policy legal_documents_admin_write on public.legal_documents
  for all to authenticated
  using (public.bl_is_super_admin()) with check (public.bl_is_super_admin());
drop policy if exists knowledge_articles_select_published on public.knowledge_articles;
create policy knowledge_articles_select_published on public.knowledge_articles
  for select to anon, authenticated
  using (is_published or public.bl_is_super_admin());
drop policy if exists knowledge_articles_admin_write on public.knowledge_articles;
create policy knowledge_articles_admin_write on public.knowledge_articles
  for all to authenticated
  using (public.bl_is_super_admin()) with check (public.bl_is_super_admin());
drop policy if exists content_reports_select_own_or_admin on public.content_reports;
create policy content_reports_select_own_or_admin on public.content_reports
  for select to authenticated
  using (reporter_id = auth.uid() or public.is_moderator_user());
drop policy if exists content_reports_insert_own on public.content_reports;
create policy content_reports_insert_own on public.content_reports
  for insert to authenticated with check (reporter_id = auth.uid());
drop policy if exists content_reports_update_admin on public.content_reports;
create policy content_reports_update_admin on public.content_reports
  for update to authenticated
  using (public.is_moderator_user()) with check (public.is_moderator_user());
drop policy if exists content_reports_delete_admin on public.content_reports;
create policy content_reports_delete_admin on public.content_reports
  for delete to authenticated using (public.is_moderator_user());
drop policy if exists social_links_select_public on public.social_links;
create policy social_links_select_public on public.social_links
  for select to anon, authenticated using (true);
drop policy if exists social_links_write_own on public.social_links;
create policy social_links_write_own on public.social_links
  for all to authenticated
  using (user_id = auth.uid()) with check (user_id = auth.uid());
drop policy if exists ai_history_own on public.ai_history;
create policy ai_history_own on public.ai_history
  for all to authenticated
  using (user_id = auth.uid()) with check (user_id = auth.uid());
revoke all on public.legal_documents, public.knowledge_articles,
  public.content_reports, public.social_links, public.ai_history
  from public, anon, authenticated;
grant select on public.legal_documents, public.knowledge_articles,
  public.social_links to anon, authenticated;
grant insert, update, delete on public.legal_documents,
  public.knowledge_articles to authenticated;
grant select, insert, update, delete on public.content_reports,
  public.social_links, public.ai_history to authenticated;
grant select, insert, update, delete on public.legal_documents,
  public.knowledge_articles, public.content_reports, public.social_links,
  public.ai_history to service_role;

-- push_notification_outbox: embeddable mirror of notification_push_queue
create table if not exists public.push_notification_outbox (
  id uuid primary key default gen_random_uuid(),
  user_notification_id uuid not null
    references public.user_notifications(id) on delete cascade,
  notification_id uuid, user_id uuid,
  status text not null default 'pending',
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique (user_notification_id));
alter table public.push_notification_outbox enable row level security;
drop policy if exists push_notification_outbox_select_own
  on public.push_notification_outbox;
create policy push_notification_outbox_select_own
  on public.push_notification_outbox for select to authenticated
  using (public.is_banterlore_owner(user_id::text));
revoke all on public.push_notification_outbox from public, anon, authenticated;
grant select on public.push_notification_outbox to authenticated;
grant select, insert, update, delete on public.push_notification_outbox
  to service_role;
insert into public.push_notification_outbox
  (user_notification_id, notification_id, user_id, status, created_at)
  select un.id, q.notification_id, q.user_id, q.status, q.created_at
    from public.notification_push_queue q
    join public.user_notifications un
      on un.notification_id = q.notification_id and un.user_id = q.user_id
  on conflict (user_notification_id) do update
    set status = excluded.status, updated_at = now();
update public.user_notifications un set push_dispatched_at = q.sent_at
  from public.notification_push_queue q
 where q.notification_id = un.notification_id and q.user_id = un.user_id
   and q.sent_at is not null and un.push_dispatched_at is null;

create or replace function public.bl_sync_push_outbox()
returns trigger language plpgsql security definer
set search_path = public, pg_temp as $$
begin
  insert into public.push_notification_outbox
    (user_notification_id, notification_id, user_id, status)
    select un.id, new.notification_id, new.user_id, new.status
      from public.user_notifications un
     where un.notification_id = new.notification_id
       and un.user_id = new.user_id
  on conflict (user_notification_id) do update
    set status = excluded.status, updated_at = now();
  if new.sent_at is not null then
    update public.user_notifications
       set push_dispatched_at = coalesce(push_dispatched_at, new.sent_at)
     where notification_id = new.notification_id and user_id = new.user_id;
  end if;
  return new;
end $$;
revoke all on function public.bl_sync_push_outbox()
  from public, anon, authenticated;
drop trigger if exists notification_push_queue_sync_outbox
  on public.notification_push_queue;
create trigger notification_push_queue_sync_outbox
  after insert or update of status, sent_at
  on public.notification_push_queue
  for each row execute function public.bl_sync_push_outbox();

-- ------------------------------------------------------------ seen items
create table if not exists public.user_seen_items (
  device_hash text not null check (device_hash ~ '^[0-9a-f]{64}$'),
  user_id uuid,
  item_type text not null check (item_type in
    ('post','song','movie','live','product')),
  item_id text not null check (length(item_id) between 1 and 128),
  seen_count integer not null default 1 check (seen_count >= 1),
  last_seen_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key (device_hash, item_type, item_id));
create index if not exists user_seen_items_user_idx
  on public.user_seen_items(user_id, last_seen_at desc);
alter table public.user_seen_items enable row level security;
revoke all on public.user_seen_items from public, anon, authenticated;
grant select, insert, update, delete on public.user_seen_items to service_role;

create or replace function public.sync_seen_items_batch(
  p_device_hash text, p_items jsonb)
returns integer language plpgsql security definer
set search_path = public, pg_temp as $$
declare v_n integer := 0; v_item jsonb; v_type text; v_id text;
        v_count integer; v_ts timestamptz;
begin
  if coalesce(p_device_hash,'') !~ '^[0-9a-f]{64}$'
     or jsonb_typeof(coalesce(p_items,'null'::jsonb)) <> 'array' then
    raise exception 'Invalid seen-items payload' using errcode = '22023';
  end if;
  for v_item in select * from jsonb_array_elements(p_items) limit 200 loop
    v_type := case lower(coalesce(v_item->>'item_type','post'))
      when 'song' then 'song' when 'song_clip' then 'song'
      when 'music' then 'song' when 'audio' then 'song'
      when 'movie' then 'movie' when 'film' then 'movie'
      when 'cinema' then 'movie'
      when 'live' then 'live' when 'stream' then 'live'
      when 'live_stream' then 'live'
      when 'product' then 'product' when 'shop' then 'product'
      when 'shop_product' then 'product' when 'item' then 'product'
      else 'post' end;
    v_id := btrim(coalesce(v_item->>'item_id',''));
    continue when length(v_id) < 1 or length(v_id) > 128;
    v_count := least(greatest(coalesce((v_item->>'seen_count')::integer,1),1),100000);
    begin
      v_ts := coalesce((v_item->>'last_seen_at')::timestamptz, now());
    exception when others then v_ts := now(); end;
    v_ts := least(v_ts, now() + interval '5 minutes');
    insert into public.user_seen_items
      (device_hash, user_id, item_type, item_id, seen_count, last_seen_at)
    values (p_device_hash, auth.uid(), v_type, v_id, v_count, v_ts)
    on conflict (device_hash, item_type, item_id) do update set
      user_id = coalesce(excluded.user_id, public.user_seen_items.user_id),
      seen_count = greatest(public.user_seen_items.seen_count,
                            excluded.seen_count),
      last_seen_at = greatest(public.user_seen_items.last_seen_at,
                              excluded.last_seen_at),
      updated_at = now();
    v_n := v_n + 1;
  end loop;
  return v_n;
end $$;
revoke all on function public.sync_seen_items_batch(text,jsonb) from public;
grant execute on function public.sync_seen_items_batch(text,jsonb)
  to anon, authenticated, service_role;

create or replace function public.get_seen_items_window(
  p_device_hash text, p_days integer default 30)
returns table (item_type text, item_id text, seen_count integer,
               last_seen_at timestamptz)
language sql stable security definer set search_path = public, pg_temp as $$
  select s.item_type, s.item_id, s.seen_count, s.last_seen_at
    from public.user_seen_items s
   where s.device_hash = p_device_hash
     and p_device_hash ~ '^[0-9a-f]{64}$'
     and s.last_seen_at >= now()
         - make_interval(days => least(greatest(coalesce(p_days,30),1),90))
   order by s.last_seen_at desc
   limit 3000
$$;
revoke all on function public.get_seen_items_window(text,integer) from public;
grant execute on function public.get_seen_items_window(text,integer)
  to anon, authenticated, service_role;

-- ------------------------------------------------------------ count RPCs
create or replace function public.get_subscriber_count(_user_id uuid)
returns bigint language sql stable security definer
set search_path = public, pg_temp as $$
  select count(*) from public.subscriptions
   where subscribed_to_id = _user_id
$$;
create or replace function public.get_user_subscriber_count(_user_id uuid)
returns bigint language sql stable security definer
set search_path = public, pg_temp as $$
  select public.get_subscriber_count(_user_id)
$$;
create or replace function public.get_user_follower_count(_user_id uuid)
returns bigint language sql stable security definer
set search_path = public, pg_temp as $$
  select count(*) from public.follows where following_id = _user_id
$$;
create or replace function public.get_repost_count(_post_id uuid)
returns bigint language sql stable security definer
set search_path = public, pg_temp as $$
  select count(*) from public.reposts where post_id = _post_id
$$;
revoke all on function public.get_subscriber_count(uuid),
  public.get_user_subscriber_count(uuid),
  public.get_user_follower_count(uuid), public.get_repost_count(uuid)
  from public;
grant execute on function public.get_subscriber_count(uuid),
  public.get_user_subscriber_count(uuid),
  public.get_user_follower_count(uuid), public.get_repost_count(uuid)
  to anon, authenticated, service_role;

-- ------------------------------------------------- invite rules + gating
alter table public.invite_win_campaigns
  add column if not exists eligible_countries text[] not null default array['KE'];
alter table public.invite_win_campaigns
  add column if not exists min_age integer not null default 18
  check (min_age between 13 and 99);
alter table public.invite_win_campaigns
  add column if not exists free_entry_url text;
alter table public.invite_win_campaigns
  add column if not exists draw_within_days integer not null default 7
  check (draw_within_days between 1 and 90);
alter table public.invite_win_campaigns
  add column if not exists claim_days integer not null default 14
  check (claim_days between 1 and 180);
alter table public.invite_win_campaigns
  add column if not exists sponsor_legal_name text;
alter table public.invite_win_campaigns
  add column if not exists contact_email text;
alter table public.invite_win_campaigns
  add column if not exists rules_version integer not null default 1;
alter table public.invite_win_campaigns
  add column if not exists rules_updated_at timestamptz not null default now();

create table if not exists public.invite_win_free_entries (
  id uuid primary key default gen_random_uuid(),
  campaign_id uuid not null
    references public.invite_win_campaigns(id) on delete cascade,
  user_id uuid not null,
  status text not null default 'entered'
    check (status in ('entered','under_review','rejected','void')),
  created_at timestamptz not null default now(),
  unique (campaign_id, user_id));
alter table public.invite_win_free_entries enable row level security;
drop policy if exists invite_free_entries_select_own
  on public.invite_win_free_entries;
create policy invite_free_entries_select_own
  on public.invite_win_free_entries for select to authenticated
  using (user_id = auth.uid() or public.bl_is_super_admin());
revoke all on public.invite_win_free_entries from public, anon, authenticated;
grant select on public.invite_win_free_entries to authenticated;
grant select, insert, update, delete on public.invite_win_free_entries
  to service_role;

-- Free entry (AMOE): equal standing, one per person per campaign,
-- only while published, age + country gated from the profile.
create or replace function public.invite_win_submit_free_entry()
returns jsonb language plpgsql security definer
set search_path = public, pg_temp as $$
declare v_uid uuid := auth.uid(); v_c public.invite_win_campaigns%rowtype;
        v_dob date; v_country text; v_id uuid;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  select * into v_c from public.invite_win_campaigns
   where status = 'published' and now() >= starts_at and now() < ends_at
   order by starts_at desc limit 1;
  if v_c.id is null then
    return jsonb_build_object('success', false, 'code', 'no_live_campaign',
      'error', 'No Invite & Win campaign is currently running');
  end if;
  select date_of_birth, upper(coalesce(country_code,''))
    into v_dob, v_country from public.profiles where user_id = v_uid;
  if v_dob is null
     or v_dob > (current_date - make_interval(years => v_c.min_age))::date then
    return jsonb_build_object('success', false, 'code', 'age_not_verified',
      'error', 'You must be ' || v_c.min_age || ' or older to enter');
  end if;
  if coalesce(array_length(v_c.eligible_countries,1),0) > 0
     and not (v_country = any (v_c.eligible_countries)) then
    return jsonb_build_object('success', false, 'code', 'country_ineligible',
      'error', 'This campaign is not open in your country');
  end if;
  insert into public.invite_win_free_entries(campaign_id, user_id)
  values (v_c.id, v_uid)
  on conflict (campaign_id, user_id) do nothing
  returning id into v_id;
  return jsonb_build_object('success', true,
    'already_entered', v_id is null, 'campaign_id', v_c.id);
end $$;
revoke all on function public.invite_win_submit_free_entry()
  from public, anon;
grant execute on function public.invite_win_submit_free_entry()
  to authenticated, service_role;

create or replace function public.admin_configure_invite_rules(
  p_campaign_id uuid, p_eligible_countries text[] default null,
  p_min_age integer default null, p_free_entry_url text default null,
  p_draw_within_days integer default null, p_claim_days integer default null,
  p_sponsor_legal_name text default null, p_contact_email text default null,
  p_reason text default null)
returns jsonb language plpgsql security definer
set search_path = public, pg_temp as $$
declare v_c public.invite_win_campaigns%rowtype;
begin
  perform public.bl_require_super_admin();
  select * into v_c from public.invite_win_campaigns
   where id = p_campaign_id for update;
  if not found then
    raise exception 'Campaign not found' using errcode = 'P0002';
  end if;
  if v_c.status = 'published' then
    raise exception 'Published campaign rules are locked; pause or create the next campaign';
  end if;
  update public.invite_win_campaigns set
    eligible_countries = coalesce(
      (select array_agg(upper(btrim(c))) from unnest(p_eligible_countries) c
        where btrim(c) ~ '^[A-Za-z]{2}$'), eligible_countries),
    min_age = coalesce(p_min_age, min_age),
    free_entry_url = coalesce(nullif(btrim(p_free_entry_url),''), free_entry_url),
    draw_within_days = coalesce(p_draw_within_days, draw_within_days),
    claim_days = coalesce(p_claim_days, claim_days),
    sponsor_legal_name = coalesce(nullif(btrim(p_sponsor_legal_name),''),
                                  sponsor_legal_name),
    contact_email = coalesce(nullif(btrim(p_contact_email),''), contact_email),
    rules_version = rules_version + 1,
    rules_updated_at = now(), updated_at = now()
   where id = p_campaign_id returning * into v_c;
  insert into public.badge_admin_audit
    (actor_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), 'invite_campaign_rules_configured',
    'invite_win_campaign', p_campaign_id,
    jsonb_build_object('rules_version', v_c.rules_version,
                       'reason', p_reason));
  return jsonb_build_object('success', true, 'campaign_id', v_c.id,
    'eligible_countries', v_c.eligible_countries, 'min_age', v_c.min_age,
    'free_entry_url', v_c.free_entry_url,
    'draw_within_days', v_c.draw_within_days, 'claim_days', v_c.claim_days,
    'sponsor_legal_name', v_c.sponsor_legal_name,
    'contact_email', v_c.contact_email,
    'rules_version', v_c.rules_version,
    'rules_updated_at', v_c.rules_updated_at,
    'rules_complete', public.bl_invite_rules_complete(v_c));
end $$;

create or replace function public.bl_invite_rules_complete(
  p_c public.invite_win_campaigns)
returns boolean language sql immutable as $$
  select coalesce(array_length(p_c.eligible_countries,1),0) > 0
     and p_c.min_age >= 18
     and nullif(btrim(coalesce(p_c.free_entry_url,'')),'') is not null
     and nullif(btrim(coalesce(p_c.sponsor_legal_name,'')),'') is not null
     and nullif(btrim(coalesce(p_c.contact_email,'')),'') is not null
     and p_c.draw_within_days > 0 and p_c.claim_days > 0
$$;
revoke all on function public.bl_invite_rules_complete(public.invite_win_campaigns)
  from public, anon, authenticated;
grant execute on function
  public.bl_invite_rules_complete(public.invite_win_campaigns) to service_role;
revoke all on function public.admin_configure_invite_rules(
  uuid,text[],integer,text,integer,integer,text,text,text) from public, anon;
grant execute on function public.admin_configure_invite_rules(
  uuid,text[],integer,text,integer,integer,text,text,text)
  to authenticated, service_role;

-- Publish gate: rules must be complete first. Campaign NOT published here.
do $$
declare v_def text;
begin
  select pg_get_functiondef(p.oid) into v_def
    from pg_proc p join pg_namespace n on n.oid = p.pronamespace
   where n.nspname = 'public' and p.proname = 'invite_win_publish_campaign';
  if v_def is null then raise exception 'invite_win_publish_campaign missing'; end if;
  if position('bl_invite_rules_complete' in v_def) = 0 then
    v_def := replace(v_def,
      'update public.invite_win_campaigns set',
      'if not exists (select 1 from public.invite_win_campaigns c '
      || 'where c.id = p_campaign_id and c.status = ''draft'' '
      || 'and public.bl_invite_rules_complete(c)) then '
      || 'raise exception ''Invite & Win rules are incomplete: set eligible '
      || 'countries, min age 18+, free-entry URL, sponsor legal name and '
      || 'contact email before publishing'' using errcode = ''42501''; '
      || 'end if; update public.invite_win_campaigns set');
    execute v_def;
  end if;
end $$;

-- Dashboard + progress/status aliases expose the rules fields.
do $$
declare v_def text;
begin
  select pg_get_functiondef(p.oid) into v_def
    from pg_proc p join pg_namespace n on n.oid = p.pronamespace
   where n.nspname = 'public' and p.proname = 'invite_win_get_dashboard';
  if v_def is not null and position('eligible_countries' in v_def) = 0 then
    v_def := replace(v_def,
      '''finalized_at'', v_campaign.finalized_at),',
      '''finalized_at'', v_campaign.finalized_at, '
      || '''eligible_countries'', v_campaign.eligible_countries, '
      || '''min_age'', v_campaign.min_age, '
      || '''free_entry_url'', v_campaign.free_entry_url, '
      || '''draw_within_days'', v_campaign.draw_within_days, '
      || '''claim_days'', v_campaign.claim_days, '
      || '''sponsor_legal_name'', v_campaign.sponsor_legal_name, '
      || '''contact_email'', v_campaign.contact_email, '
      || '''rules_version'', v_campaign.rules_version, '
      || '''rules_updated_at'', v_campaign.rules_updated_at, '
      || '''rules_complete'', public.bl_invite_rules_complete(v_campaign)),');
    execute v_def;
  end if;
end $$;

create or replace function public.get_invite_status()
returns jsonb language sql stable security definer
set search_path = public, pg_temp as $$
  select public.invite_win_get_dashboard()
$$;
create or replace function public.get_user_invite_progress(
  p_user_id uuid default null)
returns jsonb language plpgsql stable security definer
set search_path = public, pg_temp as $$
begin
  if auth.uid() is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if p_user_id is not null and p_user_id <> auth.uid()
     and not public.bl_is_super_admin() then
    raise exception 'Not authorized' using errcode = '42501';
  end if;
  return public.invite_win_get_dashboard();
end $$;
revoke all on function public.get_invite_status(),
  public.get_user_invite_progress(uuid) from public, anon;
grant execute on function public.get_invite_status(),
  public.get_user_invite_progress(uuid) to authenticated, service_role;

-- ------------------------------------------- delete residual: text = uuid
do $$
declare v_def text;
begin
  select pg_get_functiondef(p.oid) into v_def
    from pg_proc p join pg_namespace n on n.oid = p.pronamespace
   where n.nspname = 'public' and p.proname = 'reset_artist_claim';
  if v_def is not null then
    v_def := replace(v_def,
      'DELETE FROM public.video_view_events WHERE content_id = ANY(v_all_deleted_ids);',
      'DELETE FROM public.video_view_events WHERE content_id = ANY(v_all_deleted_text_ids);');
    execute v_def;
  end if;
end $$;

-- --------------------------------------- rates refresh: ready, not armed
-- Cron installed INACTIVE. Hillary sets RATES_REFRESH_SECRET (function
-- secret) + Vault 'rates_refresh_secret' (same value), then activates:
--   select cron.alter_job(jobid, active := true) from cron.job
--    where jobname = 'banterlore-exchange-rates-refresh';
do $$
declare v_job bigint;
begin
  if exists (select 1 from pg_extension where extname = 'pg_cron')
     and exists (select 1 from pg_extension where extname = 'pg_net')
     and not exists (select 1 from cron.job
                      where jobname = 'banterlore-exchange-rates-refresh') then
    v_job := cron.schedule('banterlore-exchange-rates-refresh', '15 6 * * *',
      $cron$select net.http_post(
        url := 'https://yjninmwqalgwkqbqythw.supabase.co/functions/v1/exchange-rates-refresh',
        headers := jsonb_build_object('Content-Type','application/json',
          'x-cron-secret', (select decrypted_secret
                              from vault.decrypted_secrets
                             where name = 'rates_refresh_secret')),
        body := '{}'::jsonb);$cron$);
    perform cron.alter_job(v_job, active := false);
  end if;
end $$;

notify pgrst, 'reload schema';
commit;
