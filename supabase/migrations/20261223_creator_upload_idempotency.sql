-- Stable client upload IDs make post submission idempotent across worker retries.
begin;
alter table public.user_posts add column if not exists creator_upload_id text;
create unique index if not exists user_posts_creator_upload_id_uidx
  on public.user_posts(user_id, creator_upload_id)
  where creator_upload_id is not null;
commit;
