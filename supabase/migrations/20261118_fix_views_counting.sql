-- ============================================================================
-- BANTERLORE: POST VIEWS COUNTING & REAL-TIME SYNCHRONIZATION FIX (V2)
-- Safe to run in Supabase SQL Editor (Handles existing columns & tables safely)
-- ============================================================================

BEGIN;

-- 1. Ensure public.post_views table exists
CREATE TABLE IF NOT EXISTS public.post_views (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  post_id text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

-- 2. Safely add missing columns to public.post_views if table already existed without them
ALTER TABLE public.post_views
  ADD COLUMN IF NOT EXISTS viewer_id uuid,
  ADD COLUMN IF NOT EXISTS device_id text,
  ADD COLUMN IF NOT EXISTS post_type text DEFAULT 'post';

CREATE INDEX IF NOT EXISTS idx_post_views_post_id ON public.post_views(post_id);
CREATE INDEX IF NOT EXISTS idx_post_views_viewer_id ON public.post_views(viewer_id);
CREATE INDEX IF NOT EXISTS idx_post_views_created_at ON public.post_views(created_at DESC);

-- 3. Ensure user_posts has views_count column
ALTER TABLE public.user_posts
  ADD COLUMN IF NOT EXISTS views_count integer NOT NULL DEFAULT 0;

-- 4. Permissive Row Level Security (RLS) for post_views
ALTER TABLE public.post_views ENABLE ROW LEVEL SECURITY;

DO $$
DECLARE pol record;
BEGIN
  FOR pol IN
    SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'post_views'
  LOOP
    EXECUTE format('DROP POLICY IF EXISTS %I ON public.post_views;', pol.policyname);
  END LOOP;
END $$;

CREATE POLICY "post_views_select_all"
  ON public.post_views
  FOR SELECT
  TO anon, authenticated
  USING (true);

CREATE POLICY "post_views_insert_all"
  ON public.post_views
  FOR INSERT
  TO anon, authenticated
  WITH CHECK (true);

GRANT SELECT, INSERT ON TABLE public.post_views TO anon, authenticated, service_role;

-- 5. Automatic increment trigger on post_views INSERT
CREATE OR REPLACE FUNCTION public.handle_post_view_increment()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
  IF NEW.post_id IS NOT NULL THEN
    UPDATE public.user_posts
    SET views_count = COALESCE(views_count, 0) + 1
    WHERE id::text = NEW.post_id::text;
  END IF;
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_increment_post_views ON public.post_views;
CREATE TRIGGER trg_increment_post_views
  AFTER INSERT ON public.post_views
  FOR EACH ROW
  EXECUTE FUNCTION public.handle_post_view_increment();

-- 6. Function to safely record a post view via RPC
DROP FUNCTION IF EXISTS public.record_post_view(text, uuid, text, text);

CREATE OR REPLACE FUNCTION public.record_post_view(
  p_post_id text,
  p_viewer_id uuid DEFAULT NULL,
  p_device_id text DEFAULT NULL,
  p_post_type text DEFAULT 'post'
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_new_views integer := 0;
BEGIN
  IF p_post_id IS NULL OR trim(p_post_id) = '' THEN
    RETURN jsonb_build_object('success', false, 'views_count', 0);
  END IF;

  INSERT INTO public.post_views (post_id, viewer_id, device_id, post_type)
  VALUES (trim(p_post_id), p_viewer_id, p_device_id, COALESCE(p_post_type, 'post'));

  SELECT COALESCE(views_count, 0) INTO v_new_views
  FROM public.user_posts
  WHERE id::text = trim(p_post_id);

  RETURN jsonb_build_object('success', true, 'views_count', v_new_views);
EXCEPTION WHEN OTHERS THEN
  RETURN jsonb_build_object('success', false, 'views_count', 0);
END;
$$;

GRANT EXECUTE ON FUNCTION public.record_post_view(text, uuid, text, text) TO anon, authenticated, service_role;

-- 7. Backfill existing view counts into user_posts
UPDATE public.user_posts up
SET views_count = GREATEST(
  COALESCE(up.views_count, 0),
  (SELECT count(*)::int FROM public.post_views pv WHERE pv.post_id::text = up.id::text)
);

NOTIFY pgrst, 'reload schema';

COMMIT;
