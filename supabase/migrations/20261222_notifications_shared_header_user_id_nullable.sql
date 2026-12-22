-- Modern notifications use one shared notification row plus user_notifications recipient rows.
-- Keep the legacy user_id column/FK for older rows, but allow it to be NULL for shared notifications.
ALTER TABLE public.notifications
  ALTER COLUMN user_id DROP NOT NULL;
