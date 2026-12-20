-- ============================================================================
-- BanterLore: Unified Cross-Feed Seen-History & Fair-Shuffle Rotation Sync
-- Syncs seen/watched history across BOTH user account (user_id) and device
-- (SHA-256 device_hash) for Explore, Music, Live, Movie, Shop, Search, and
-- Native Feed with a 7-day cooldown and recycling window.
-- ============================================================================

CREATE TABLE IF NOT EXISTS public.user_seen_items (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID REFERENCES public.profiles(user_id) ON DELETE CASCADE,
  device_hash TEXT NOT NULL,
  item_type TEXT NOT NULL CHECK (item_type IN ('post', 'song', 'movie', 'live', 'product')),
  item_id TEXT NOT NULL,
  seen_count INT NOT NULL DEFAULT 1,
  last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_user_seen_items_device_unique
  ON public.user_seen_items(device_hash, item_type, item_id);

CREATE INDEX IF NOT EXISTS idx_user_seen_items_user_lookup
  ON public.user_seen_items(user_id, item_type, last_seen_at DESC)
  WHERE user_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_user_seen_items_device_lookup
  ON public.user_seen_items(device_hash, item_type, last_seen_at DESC);

ALTER TABLE public.user_seen_items ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "user_seen_items_own_select" ON public.user_seen_items;
CREATE POLICY "user_seen_items_own_select"
  ON public.user_seen_items FOR SELECT
  TO authenticated
  USING (user_id = auth.uid());

-- Batched upsert RPC (callable by anon guests via device_hash & authenticated users)
CREATE OR REPLACE FUNCTION public.sync_seen_items_batch(
  p_device_hash TEXT,
  p_items JSONB
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid UUID := auth.uid();
  v_hash TEXT := trim(COALESCE(p_device_hash, ''));
  v_elem JSONB;
  v_type TEXT;
  v_item_id TEXT;
  v_count INT;
  v_ts TIMESTAMPTZ;
  v_upserted INT := 0;
BEGIN
  IF v_hash = '' OR length(v_hash) < 8 THEN
    RETURN jsonb_build_object('success', false, 'error', 'Invalid device hash');
  END IF;

  IF p_items IS NULL OR jsonb_typeof(p_items) <> 'array' THEN
    RETURN jsonb_build_object('success', true, 'upserted', 0);
  END IF;

  FOR v_elem IN SELECT * FROM jsonb_array_elements(p_items) LIMIT 200
  LOOP
    BEGIN
      v_type := lower(trim(COALESCE(v_elem->>'item_type', 'post')));
      IF v_type IN ('song_clip', 'music', 'audio') THEN
        v_type := 'song';
      ELSIF v_type IN ('film', 'cinema') THEN
        v_type := 'movie';
      ELSIF v_type IN ('stream', 'live_stream') THEN
        v_type := 'live';
      ELSIF v_type IN ('shop', 'shop_product', 'item') THEN
        v_type := 'product';
      ELSIF v_type NOT IN ('post', 'song', 'movie', 'live', 'product') THEN
        v_type := 'post';
      END IF;

      v_item_id := trim(COALESCE(v_elem->>'item_id', ''));
      IF v_item_id = '' THEN
        CONTINUE;
      END IF;

      v_count := GREATEST(1, COALESCE((v_elem->>'seen_count')::INT, 1));
      BEGIN
        v_ts := COALESCE((v_elem->>'last_seen_at')::TIMESTAMPTZ, NOW());
      EXCEPTION WHEN OTHERS THEN
        v_ts := NOW();
      END;

      INSERT INTO public.user_seen_items (user_id, device_hash, item_type, item_id, seen_count, last_seen_at)
      VALUES (v_uid, v_hash, v_type, v_item_id, v_count, v_ts)
      ON CONFLICT (device_hash, item_type, item_id) DO UPDATE
        SET user_id = COALESCE(EXCLUDED.user_id, public.user_seen_items.user_id),
            seen_count = GREATEST(public.user_seen_items.seen_count, EXCLUDED.seen_count),
            last_seen_at = GREATEST(public.user_seen_items.last_seen_at, EXCLUDED.last_seen_at);

      v_upserted := v_upserted + 1;
    EXCEPTION WHEN OTHERS THEN
      CONTINUE;
    END;
  END LOOP;

  RETURN jsonb_build_object('success', true, 'upserted', v_upserted);
END;
$$;

REVOKE ALL ON FUNCTION public.sync_seen_items_batch(TEXT, JSONB) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.sync_seen_items_batch(TEXT, JSONB) TO anon, authenticated, service_role;

-- Fetch unified seen history across user account AND device within rolling window
CREATE OR REPLACE FUNCTION public.get_seen_items_window(
  p_device_hash TEXT,
  p_days INT DEFAULT 30
)
RETURNS TABLE (
  item_type TEXT,
  item_id TEXT,
  seen_count INT,
  last_seen_at TIMESTAMPTZ
)
LANGUAGE sql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT
    usi.item_type,
    usi.item_id,
    MAX(usi.seen_count)::INT AS seen_count,
    MAX(usi.last_seen_at) AS last_seen_at
  FROM public.user_seen_items usi
  WHERE usi.last_seen_at >= NOW() - make_interval(days => GREATEST(1, LEAST(COALESCE(p_days, 30), 90)))
    AND (
      (auth.uid() IS NOT NULL AND usi.user_id = auth.uid())
      OR (trim(COALESCE(p_device_hash, '')) <> '' AND usi.device_hash = trim(p_device_hash))
    )
  GROUP BY usi.item_type, usi.item_id
  ORDER BY MAX(usi.last_seen_at) DESC
  LIMIT 2500;
$$;

REVOKE ALL ON FUNCTION public.get_seen_items_window(TEXT, INT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_seen_items_window(TEXT, INT) TO anon, authenticated, service_role;
