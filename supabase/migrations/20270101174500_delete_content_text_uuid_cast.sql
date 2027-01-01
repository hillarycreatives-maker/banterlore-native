-- Fix 42883 text = uuid in delete_content_everywhere:
-- video_view_events.content_id is text, v_cleanup_ids is uuid[].
-- Every delete rolled back, so songs stayed and no tombstone persisted.
do $$
declare
  v_def text;
  v_old text := 'delete from public.video_view_events where content_id = any (v_cleanup_ids);';
  v_new text := 'delete from public.video_view_events where content_id = any (select x::text from unnest(v_cleanup_ids) as x);';
begin
  select pg_get_functiondef(p.oid) into v_def
  from pg_proc p
  join pg_namespace n on n.oid = p.pronamespace
  where n.nspname = 'public'
    and p.proname = 'delete_content_everywhere'
    and pg_get_function_identity_arguments(p.oid) = 'p_content_id uuid, p_content_type text, p_actor_auth_id uuid';

  if v_def is null then
    raise exception 'delete_content_everywhere(uuid,text,uuid) not found';
  end if;

  if position(v_new in v_def) > 0 then
    raise notice 'cast fix already applied';
    return;
  end if;

  if position(v_old in v_def) = 0 then
    raise exception 'expected video_view_events delete line not found; refusing blind patch';
  end if;

  execute replace(v_def, v_old, v_new);
end $$;
