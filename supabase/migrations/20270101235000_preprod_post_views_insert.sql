-- BanterLore pre-prod follow-up (2027-01-01): native clients insert
-- post_views directly (POST 403 flood). Allow it, but server-guarded:
-- identity forced to the caller, boost flag cleared, owner resolved
-- server-side, 30-minute dedupe per viewer/device+post (silent skip).
-- Monetizable-view gating stays on video_view_events/record_video_view.
-- Also fixes the one mutable-search_path advisor warning.
-- Idempotent.

begin;

alter function public.bl_invite_rules_complete(public.invite_win_campaigns)
  set search_path = public, pg_temp;

grant select (id, user_id, viewer_id, boost_id)
  on public.post_views to anon, authenticated;
grant insert (post_id, user_id, viewer_id, device_id, post_type, owner_id,
              is_boosted, boost_id, ip_hash)
  on public.post_views to anon, authenticated;

drop policy if exists post_views_insert_guarded on public.post_views;
create policy post_views_insert_guarded on public.post_views
  for insert to anon, authenticated with check (true);

create or replace function public.bl_guard_post_view_insert()
returns trigger language plpgsql security definer
set search_path = public, pg_temp as $$
begin
  if auth.uid() is not null then
    new.user_id := null;  -- FK to profiles(id); live rows keep it null
    new.viewer_id := auth.uid();
  else
    new.user_id := null;
    new.viewer_id := null;
    if nullif(btrim(coalesce(new.device_id,'')),'') is null then
      return null;
    end if;
  end if;
  new.is_boosted := false;
  new.boost_id := null;
  new.ip_hash := null;
  select up.user_id into new.owner_id
    from public.user_posts up where up.id = new.post_id;
  if exists (
    select 1 from public.post_views pv
     where pv.post_id = new.post_id
       and pv.created_at >= now() - interval '30 minutes'
       and ((new.viewer_id is not null and pv.viewer_id = new.viewer_id)
         or (new.device_id is not null and pv.device_id = new.device_id))
  ) then
    return null;
  end if;
  return new;
end $$;
revoke all on function public.bl_guard_post_view_insert()
  from public, anon, authenticated;
drop trigger if exists post_views_guard_insert on public.post_views;
create trigger post_views_guard_insert
  before insert on public.post_views
  for each row execute function public.bl_guard_post_view_insert();

notify pgrst, 'reload schema';
commit;
