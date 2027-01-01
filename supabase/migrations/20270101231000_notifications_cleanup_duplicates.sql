-- Historical cleanup, run AFTER 20270101230000 and after clients/Edge are on
-- the canonical pipeline. Archive-only: nothing is deleted, every change is
-- reversible with `update user_notifications set archived_at=null where ...`.
-- Preview counts first with tests/preflight_counts.sql.
begin;

-- A. Follow: one visible row per recipient per UTC day (the newest), with
--    actor_count/actor_ids reflecting that day's distinct followers.
--    Live evidence 2027-01-01: 907 follow rows, 483 recipient/actor pairs
--    duplicated, 717 extra rows; 889 'follow_trg:...:<epoch>' + 13 client
--    'follow:...:<epoch-ms>' + 5 'group:follow:...' rows coexisting.
with ranked as (
  select un.id as un_id, n.id as n_id, un.user_id,
         row_number() over (
           partition by un.user_id,
                        date_trunc('day', un.activity_at at time zone 'UTC')
           order by un.activity_at desc, un.id desc) as rn,
         count(*) over (
           partition by un.user_id,
                        date_trunc('day', un.activity_at at time zone 'UTC')) as day_rows
    from public.user_notifications un
    join public.notifications n on n.id = un.notification_id
   where n.event_type = 'follow' and un.archived_at is null
), keepers as (
  select * from ranked where rn = 1 and day_rows > 1
), day_actors as (
  select un.user_id,
         date_trunc('day', un.activity_at at time zone 'UTC') as day,
         array_agg(distinct n.sender_id) filter (where n.sender_id is not null)
           as actor_ids
    from public.user_notifications un
    join public.notifications n on n.id = un.notification_id
   where n.event_type = 'follow' and un.archived_at is null
   group by 1, 2
)
update public.notifications n set
  group_key = 'follow:' || k.user_id::text || ':' ||
              to_char(un.activity_at at time zone 'UTC','YYYY-MM-DD'),
  actor_ids = coalesce(d.actor_ids, n.actor_ids),
  actor_count = greatest(coalesce(array_length(d.actor_ids,1),1),1)
  from keepers k
  join public.user_notifications un on un.id = k.un_id
  left join day_actors d
    on d.user_id = k.user_id
   and d.day = date_trunc('day', un.activity_at at time zone 'UTC')
 where n.id = k.n_id;

with ranked as (
  select un.id as un_id,
         row_number() over (
           partition by un.user_id,
                        date_trunc('day', un.activity_at at time zone 'UTC')
           order by un.activity_at desc, un.id desc) as rn
    from public.user_notifications un
    join public.notifications n on n.id = un.notification_id
   where n.event_type = 'follow' and un.archived_at is null
)
update public.user_notifications un set archived_at = now()
  from ranked r where un.id = r.un_id and r.rn > 1;

-- B. Like/comment/repost family: one visible row per recipient+target+day.
with ranked as (
  select un.id as un_id,
         row_number() over (
           partition by un.user_id, n.event_type, n.event_id,
                        date_trunc('day', un.activity_at at time zone 'UTC')
           order by un.activity_at desc, un.id desc) as rn
    from public.user_notifications un
    join public.notifications n on n.id = un.notification_id
   where n.event_type in ('like','comment','comment_like','comment_reply','repost')
     and n.event_id is not null and un.archived_at is null
)
update public.user_notifications un set archived_at = now()
  from ranked r where un.id = r.un_id and r.rn > 1;

-- C. Old, already-read verification notices leave the list (unread ones stay,
--    at their true activity_at position). Comment this block out if Hillary
--    wants read verification history kept visible forever.
update public.user_notifications un set archived_at = now()
  from public.notifications n
 where n.id = un.notification_id
   and un.archived_at is null and un.is_read = true
   and (n.event_type = 'verification_granted'
        or n.dedupe_key like 'verified_badge_user_%')
   and un.activity_at < now() - interval '30 days';

-- D. Never push for an archived row.
update public.notification_push_queue q set status = 'cancelled'
  from public.user_notifications un
 where un.notification_id = q.notification_id and un.user_id = q.user_id
   and un.archived_at is not null and q.status = 'pending';

commit;
