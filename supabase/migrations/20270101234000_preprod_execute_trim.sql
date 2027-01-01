-- BanterLore pre-prod EXECUTE trim (2027-01-01)
-- Advisors before: 65 anon-executable + 213 authenticated-executable
-- SECURITY DEFINER functions. Admin/money RPCs are internally guarded
-- (bl_require_super_admin / bl_is_finance_admin / is_platform_admin,
-- verified in bodies), but anon has no business calling them, and
-- trigger/internal helpers should not be RPC-callable at all.
-- Policy helpers stay anon-executable: RLS policies that reference them
-- fail with "permission denied for function" otherwise (that was the
-- is_moderator_user error flood). Public-read / anon-viewer RPCs stay.
-- service_role keeps EXECUTE on everything (Edge/cron unaffected).
-- Idempotent.

begin;

do $$
declare
  r record;
  v_anon_allow text[] := array[
    -- public reads / display config
    'badge_get_public_plan_settings','bl_convert_kes_display',
    'get_algorithm_settings','get_currency_display_config',
    'get_dynamic_trending_bundle','get_follow_counts',
    'get_monetization_criteria','get_post_view_count',
    'get_posts_view_counts','get_public_profile','get_ranked_feed',
    'get_repost_count','get_subscriber_count','get_user_follower_count',
    'get_user_subscriber_count','get_user_total_views',
    'list_virtual_gifts','music_playback_authorization',
    'badge_normalize_legal_username','extract_chat_attachment_path',
    'format_grouped_actors','same_banterlore_user','group_is_private',
    -- anon viewer / share / seen-history (device-hash keyed, capped)
    'record_post_view','record_profile_view','record_video_view',
    'increment_external_post_share','record_trending_search',
    'get_seen_items_window','sync_seen_items_batch',
    -- RLS policy helpers (caller's own status only)
    'can_read_group','can_view_chapter','can_view_comment_target',
    'can_view_post','can_view_profile_content','can_view_reaction_target',
    'can_view_song','can_view_story','has_banterlore_role',
    'is_blocked_between_caller','is_banterlore_owner',
    'is_comment_target_owner','is_editor_user','is_group_admin',
    'is_group_admin_any','is_group_member_any','is_moderator_user',
    'is_platform_admin','is_story_owner','bl_is_super_admin'];
begin
  for r in
    select p.oid, p.proname,
           pg_get_function_identity_arguments(p.oid) as args,
           pg_get_function_result(p.oid) as result
      from pg_proc p
      join pg_namespace n on n.oid = p.pronamespace
     where n.nspname = 'public' and p.prokind in ('f','p')
  loop
    -- Edge/cron path must never break
    execute format('grant execute on function public.%I(%s) to service_role',
                   r.proname, r.args);
    if r.result = 'trigger' or r.proname = 'bl_learn_preference' then
      execute format(
        'revoke execute on function public.%I(%s) from public, anon, authenticated',
        r.proname, r.args);
    elsif not (r.proname = any (v_anon_allow)) then
      execute format(
        'revoke execute on function public.%I(%s) from public, anon',
        r.proname, r.args);
    end if;
  end loop;
end $$;

-- Future functions: no implicit public EXECUTE. New RPCs must grant
-- explicitly to anon/authenticated as their contract requires.
alter default privileges for role postgres in schema public
  revoke execute on functions from public;
alter default privileges for role postgres in schema public
  grant execute on functions to service_role;

-- Seed trending searches from real post tags (hashtags table is empty).
insert into public.trending_searches (term, count, last_searched_at)
  select lower(btrim(t.tag)), count(*), max(up.created_at)
    from public.user_posts up
    cross join lateral unnest(coalesce(up.tags,'{}')) as t(tag)
   where length(btrim(t.tag)) between 2 and 80
   group by lower(btrim(t.tag))
   order by count(*) desc
   limit 100
  on conflict (lower(term)) do update
    set count = greatest(public.trending_searches.count, excluded.count),
        last_searched_at = greatest(public.trending_searches.last_searched_at,
                                    excluded.last_searched_at);

notify pgrst, 'reload schema';
commit;
