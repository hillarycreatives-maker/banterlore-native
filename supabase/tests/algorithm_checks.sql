-- Algorithm backend rollback smoke tests. Run after migration; rolls back.
begin;
create temp table fx as
select
  (select p.user_id from public.profiles p
    where exists (select 1 from public.follows f where f.follower_id = p.user_id)
    order by p.created_at limit 1) as viewer_uid,
  (select user_id from public.user_roles where role = 'super_admin' limit 1) as super_uid;
-- deterministic fixture state
delete from public.post_views where viewer_id = (select viewer_uid from fx);
update public.user_posts set views_count = 1000,
  created_at = now() - interval '30 days'
 where coalesce(is_published,false);
create temp table posts_fx as
with cand as (
  select up.id, up.user_id as creator_pid, cp.user_id as creator_uid,
         row_number() over (partition by up.user_id order by up.id) rn,
         row_number() over (order by up.id) seq
    from public.user_posts up join public.profiles cp on cp.id = up.user_id
   where coalesce(up.is_published,false)
     and coalesce(up.moderation_status,'approved') = 'approved'
     and not coalesce(up.is_muted,false)
     and cp.user_id <> (select viewer_uid from fx)
)
select * from cand where rn = 1 order by seq limit 30;
-- hot: recent + velocity; cold: brand new, low views; plain: old
update public.user_posts set created_at = now() - interval '2 days', views_count = 500
 where id = (select id from posts_fx order by seq limit 1);
update public.user_posts set created_at = now() - interval '1 hour', views_count = 0
 where id = (select id from posts_fx order by seq offset 1 limit 1);
insert into public.post_shares (post_id, user_id)
select (select id from posts_fx order by seq limit 1), p.user_id
  from public.profiles p where p.user_id <> (select viewer_uid from fx) order by p.created_at limit 5;
insert into public.post_saves (post_id, user_id)
select (select id from posts_fx order by seq limit 1), p.user_id
  from public.profiles p where p.user_id <> (select viewer_uid from fx) order by p.created_at offset 5 limit 5;
update public.user_posts set shares_count = coalesce(shares_count,0) + 5
 where id = (select id from posts_fx order by seq limit 1);

do $$
declare
  v_viewer uuid; v_super uuid; v_hot uuid; v_cold uuid; v_plain uuid;
  v_plain2 uuid; v_pin uuid; v_hot_creator uuid; r record; v_ids uuid[];
  v_page1 uuid[]; v_cursor double precision; v_cursor_id uuid;
  v_n integer; v_json jsonb; v_before integer; v_after integer;
begin
  select viewer_uid, super_uid into v_viewer, v_super from fx;
  select id, creator_uid into v_hot, v_hot_creator from posts_fx order by seq limit 1;
  select id into v_cold from posts_fx order by seq offset 1 limit 1;
  select id into v_plain from posts_fx order by seq offset 2 limit 1;
  select id into v_plain2 from posts_fx order by seq offset 3 limit 1;
  select id into v_pin from posts_fx order by seq offset 4 limit 1;
  perform set_config('request.jwt.claims',
    jsonb_build_object('sub', v_viewer, 'role','authenticated')::text, true);
  perform set_config('request.jwt.claim.sub', v_viewer::text, true);

  -- settings shape
  v_json := public.get_algorithm_settings();
  assert v_json->'weights' ? 'share' and v_json->'weights' ? 'cold_start_share'
     and v_json ? 'kill_switch', 'settings shape';

  -- ranking + cold-start slot (every 5th)
  select array_agg(post_id order by score desc) into v_ids
    from public.get_ranked_feed('for_you', 10, null, null, 'test-seed');
  assert array_length(v_ids,1) = 10, 'feed returns 10';
  assert v_ids[5] = v_cold, 'cold-start post in slot 5, got ' || v_ids::text;
  assert array_position(v_ids, v_hot) < array_position(v_ids, v_plain)
      or v_plain <> all(v_ids), 'hot outranks plain';

  -- pagination: no repeats
  select array_agg(post_id), (array_agg(score order by score desc))[5],
         (array_agg(post_id order by score desc))[5]
    into v_page1, v_cursor, v_cursor_id
    from public.get_ranked_feed('for_you', 5, null, null, 'test-seed');
  select count(*) into v_n from public.get_ranked_feed(
    'for_you', 5, v_cursor, v_cursor_id, 'test-seed') f
   where f.post_id = any(v_page1);
  assert v_n = 0, 'pagination repeats';
  select count(*) into v_n from public.get_ranked_feed(
    'for_you', 5, v_cursor, v_cursor_id, 'test-seed');
  assert v_n = 5, 'page 2 full';

  -- following: only followed creators
  select count(*) into v_n from public.get_ranked_feed('following', 20) f
    join public.user_posts up on up.id = f.post_id
    join public.profiles cp on cp.id = up.user_id
   where not exists (select 1 from public.follows fo
                      where fo.follower_id = v_viewer
                        and fo.following_id = cp.user_id);
  assert v_n = 0, 'following leaks non-followed';

  -- seen excluded
  insert into public.post_views (post_id, viewer_id) values (v_plain2, v_viewer);
  select count(*) into v_n from public.get_ranked_feed('for_you', 50, null, null, 's') f
   where f.post_id = v_plain2;
  assert v_n = 0, 'seen post shown';

  -- hidden / not-interested excluded
  perform public.record_feed_signal(v_plain, 'not_interested');
  select count(*) into v_n from public.get_ranked_feed('for_you', 50, null, null, 's') f
   where f.post_id = v_plain;
  assert v_n = 0, 'not-interested post shown';

  -- blocked excluded (both directions enforced in feed query)
  perform public.block_user(v_hot_creator);
  select count(*) into v_n from public.get_ranked_feed('for_you', 50, null, null, 's') f
   where f.post_id = v_hot;
  assert v_n = 0, 'blocked creator shown';
  perform public.unblock_user(v_hot_creator);

  -- share RPC bug fix: sharer = caller must count, once per day
  select shares_count into v_before from public.user_posts where id = v_hot;
  select new_shares_count into v_after
    from public.increment_external_post_share('post', v_hot, v_viewer);
  assert v_after = v_before + 1, 'share did not count';
  select new_shares_count into v_after
    from public.increment_external_post_share('post', v_hot, v_viewer);
  assert v_after = v_before + 1, 'share double-counted same day';

  -- toggle_save + saves_count + favorites mirror
  select saved, saves_count into r from public.toggle_save(v_hot);
  assert r.saved and r.saves_count >= 6, 'toggle_save on';
  assert exists (select 1 from public.post_favorites pf
                  join public.profiles p on p.id = pf.user_id
                 where pf.post_id = v_hot and p.user_id = v_viewer),
    'favorites mirror missing';
  select saved into r from public.toggle_save(v_hot);
  assert not r.saved, 'toggle_save off';

  -- watch completion + preference learning
  v_json := public.record_feed_signal(v_hot, 'watch', 27, 30);
  assert (v_json->>'completion_ratio')::double precision > 0.89, 'completion';
  assert (select duration_seconds from public.user_posts where id = v_hot) = 30,
    'duration stored';
  perform public.record_feed_signal(v_hot, 'like');
  assert exists (select 1 from public.user_feed_preference_scores
                  where user_id = v_viewer
                    and preference_key like 'creator:%'), 'preference learned';

  -- non-super admin update rejected
  begin
    perform public.admin_update_algorithm_settings('{"kill_switch":true}'::jsonb);
    raise exception 'non-super admin update was allowed';
  exception when insufficient_privilege then null;
  end;

  -- super admin: boost + pin + kill switch
  perform set_config('request.jwt.claims',
    jsonb_build_object('sub', v_super, 'role','authenticated')::text, true);
  perform set_config('request.jwt.claim.sub', v_super::text, true);
  perform public.admin_boost_post(v_plain2, 2, 24);
  perform public.admin_pin_post(v_pin, 1, now() + interval '1 day');
  perform set_config('request.jwt.claims',
    jsonb_build_object('sub', v_viewer, 'role','authenticated')::text, true);
  perform set_config('request.jwt.claim.sub', v_viewer::text, true);
  select post_id, is_pinned into r
    from public.get_ranked_feed('for_you', 10, null, null, 's') limit 1;
  assert r.post_id = v_pin and r.is_pinned, 'pin not first';
  select count(*) into v_n from public.get_ranked_feed('for_you', 50, null, null, 's') f
   where f.post_id = v_plain2 and f.is_boosted;
  assert v_n = 1, 'boosted flag/placement missing';

  perform set_config('request.jwt.claims',
    jsonb_build_object('sub', v_super, 'role','authenticated')::text, true);
  perform set_config('request.jwt.claim.sub', v_super::text, true);
  perform public.admin_unpin_post(v_pin);
  perform public.admin_update_algorithm_settings('{"kill_switch":true}'::jsonb);
  perform set_config('request.jwt.claims',
    jsonb_build_object('sub', v_viewer, 'role','authenticated')::text, true);
  perform set_config('request.jwt.claim.sub', v_viewer::text, true);
  -- chronological: scores are epochs, strictly non-increasing, cold (newest) first
  select array_agg(post_id order by score desc) into v_ids
    from public.get_ranked_feed('for_you', 5, null, null, 's');
  assert v_ids[1] = v_cold, 'kill switch not chronological';

  -- trending bundle no longer crashes on schema drift
  v_json := public.get_dynamic_trending_bundle(null, '{}'::uuid[]);
  assert v_json ? 'trending_posts' and v_json ? 'hashtags'
     and v_json ? 'searches', 'trending bundle shape';
  raise notice 'ALL ALGORITHM CHECKS PASSED';
end $$;
select 'ALL ALGORITHM CHECKS PASSED' as result;
rollback;
