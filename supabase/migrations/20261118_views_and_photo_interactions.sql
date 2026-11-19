-- ============================================================================
-- BANTERLORE: COMBINED PRODUCTION FIX (VIEWS COUNTING + MULTI-PHOTO INTERACTIONS)
-- Safe & idempotent — run directly in Supabase SQL Editor.
-- ============================================================================

BEGIN;

-- ============================================================================
-- PART 1: POST VIEWS COUNTING & REAL-TIME SYNC (V2)
-- ============================================================================

CREATE TABLE IF NOT EXISTS public.post_views (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  post_id text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

-- Safely add columns if public.post_views already existed with an older schema
ALTER TABLE public.post_views
  ADD COLUMN IF NOT EXISTS viewer_id uuid,
  ADD COLUMN IF NOT EXISTS device_id text,
  ADD COLUMN IF NOT EXISTS post_type text DEFAULT 'post';

CREATE INDEX IF NOT EXISTS idx_post_views_post_id ON public.post_views(post_id);
CREATE INDEX IF NOT EXISTS idx_post_views_viewer_id ON public.post_views(viewer_id);
CREATE INDEX IF NOT EXISTS idx_post_views_created_at ON public.post_views(created_at DESC);

-- Ensure user_posts has views_count column
ALTER TABLE public.user_posts
  ADD COLUMN IF NOT EXISTS views_count integer NOT NULL DEFAULT 0;

-- RLS policies for post_views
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

-- Automatic increment trigger on post_views INSERT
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

-- RPC to record a post view cleanly (called once per unique session view)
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

-- Backfill existing view counts into user_posts
UPDATE public.user_posts up
SET views_count = GREATEST(
  COALESCE(up.views_count, 0),
  (SELECT count(*)::int FROM public.post_views pv WHERE pv.post_id::text = up.id::text)
);

-- ============================================================================
-- PART 2: INDIVIDUAL MULTI-PHOTO INTERACTIONS (LIKES & REPOSTS PER PHOTO)
-- ============================================================================

CREATE TABLE IF NOT EXISTS public.photo_item_interactions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  post_id text NOT NULL,
  photo_index integer NOT NULL CHECK (photo_index >= 0),
  user_id uuid NOT NULL,
  interaction_type text NOT NULL CHECK (interaction_type IN ('like', 'repost')),
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT photo_item_interactions_unique UNIQUE (post_id, photo_index, user_id, interaction_type)
);

CREATE INDEX IF NOT EXISTS idx_photo_item_interactions_post_photo
  ON public.photo_item_interactions(post_id, photo_index);

CREATE INDEX IF NOT EXISTS idx_photo_item_interactions_user
  ON public.photo_item_interactions(user_id);

ALTER TABLE public.photo_item_interactions ENABLE ROW LEVEL SECURITY;

DO $$
DECLARE pol record;
BEGIN
  FOR pol IN
    SELECT policyname FROM pg_policies WHERE schemaname = 'public' AND tablename = 'photo_item_interactions'
  LOOP
    EXECUTE format('DROP POLICY IF EXISTS %I ON public.photo_item_interactions;', pol.policyname);
  END LOOP;

  IF to_regprocedure('public.can_view_post(text)') IS NOT NULL
     AND to_regprocedure('public.is_banterlore_owner(text)') IS NOT NULL
     AND to_regprocedure('public.is_platform_admin()') IS NOT NULL THEN
    EXECUTE '
      CREATE POLICY "photo_item_interactions_select"
        ON public.photo_item_interactions
        FOR SELECT
        TO anon, authenticated
        USING (public.can_view_post(post_id));
    ';
    EXECUTE '
      CREATE POLICY "photo_item_interactions_insert"
        ON public.photo_item_interactions
        FOR INSERT
        TO authenticated
        WITH CHECK (
          public.is_banterlore_owner(user_id::text)
          AND public.can_view_post(post_id)
        );
    ';
    EXECUTE '
      CREATE POLICY "photo_item_interactions_delete"
        ON public.photo_item_interactions
        FOR DELETE
        TO authenticated
        USING (
          public.is_banterlore_owner(user_id::text)
          OR public.is_platform_admin()
        );
    ';
  ELSE
    EXECUTE '
      CREATE POLICY "photo_item_interactions_select"
        ON public.photo_item_interactions
        FOR SELECT
        TO anon, authenticated
        USING (true);
    ';
    EXECUTE '
      CREATE POLICY "photo_item_interactions_insert"
        ON public.photo_item_interactions
        FOR INSERT
        TO authenticated
        WITH CHECK (auth.uid() = user_id);
    ';
    EXECUTE '
      CREATE POLICY "photo_item_interactions_delete"
        ON public.photo_item_interactions
        FOR DELETE
        TO authenticated
        USING (auth.uid() = user_id);
    ';
  END IF;
END $$;

GRANT SELECT ON TABLE public.photo_item_interactions TO anon;
GRANT SELECT, INSERT, DELETE ON TABLE public.photo_item_interactions TO authenticated, service_role;

NOTIFY pgrst, 'reload schema';

COMMIT;
