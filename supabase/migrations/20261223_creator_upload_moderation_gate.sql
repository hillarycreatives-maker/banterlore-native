-- New creator uploads must remain hidden until a trusted moderation workflow approves them.
-- Existing post visibility is intentionally unchanged.
BEGIN;
ALTER TABLE public.user_posts
  ALTER COLUMN moderation_status SET DEFAULT 'pending';
ALTER TABLE public.user_posts
  ALTER COLUMN is_published SET DEFAULT false;
COMMIT;
