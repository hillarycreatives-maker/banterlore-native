-- ============================================================================
-- BanterLore: Livestream Global Visibility, Schema & Realtime RLS Fix (v2)
-- Safe & idempotent — handles `live_streams` being a VIEW and `streams` being
-- the real base table. Run in Supabase SQL Editor.
-- ============================================================================

-- 1. Handle `live_streams` safely (base table OR view)
DO $$
DECLARE
    v_relkind "char";
BEGIN
    SELECT c.relkind INTO v_relkind
    FROM pg_class c
    JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname = 'public' AND c.relname = 'live_streams';

    IF v_relkind IN ('r', 'p') THEN
        -- Base table
        ALTER TABLE public.live_streams ENABLE ROW LEVEL SECURITY;

        DROP POLICY IF EXISTS "live_streams_public_select" ON public.live_streams;
        DROP POLICY IF EXISTS "Anyone can view live streams" ON public.live_streams;
        CREATE POLICY "live_streams_public_select"
            ON public.live_streams
            FOR SELECT
            TO anon, authenticated
            USING (true);

        DROP POLICY IF EXISTS "live_streams_owner_insert" ON public.live_streams;
        CREATE POLICY "live_streams_owner_insert"
            ON public.live_streams
            FOR INSERT
            TO authenticated
            WITH CHECK (
                auth.uid() = user_id
                OR EXISTS (
                    SELECT 1 FROM public.profiles p
                    WHERE p.id = live_streams.user_id AND p.user_id = auth.uid()
                )
            );

        DROP POLICY IF EXISTS "live_streams_owner_update" ON public.live_streams;
        CREATE POLICY "live_streams_owner_update"
            ON public.live_streams
            FOR UPDATE
            TO authenticated
            USING (
                auth.uid() = user_id
                OR EXISTS (
                    SELECT 1 FROM public.profiles p
                    WHERE p.id = live_streams.user_id AND p.user_id = auth.uid()
                )
            )
            WITH CHECK (
                auth.uid() = user_id
                OR EXISTS (
                    SELECT 1 FROM public.profiles p
                    WHERE p.id = live_streams.user_id AND p.user_id = auth.uid()
                )
            );

        DROP POLICY IF EXISTS "live_streams_owner_delete" ON public.live_streams;
        CREATE POLICY "live_streams_owner_delete"
            ON public.live_streams
            FOR DELETE
            TO authenticated
            USING (
                auth.uid() = user_id
                OR EXISTS (
                    SELECT 1 FROM public.profiles p
                    WHERE p.id = live_streams.user_id AND p.user_id = auth.uid()
                )
            );
    ELSIF v_relkind IN ('v', 'm') THEN
        -- View / materialized view: grant read access only
        GRANT SELECT ON public.live_streams TO anon, authenticated;
    END IF;
END $$;

-- 2. Ensure `streams` base table has expected columns, RLS policies & REPLICA IDENTITY
DO $$
DECLARE
    v_relkind "char";
BEGIN
    SELECT c.relkind INTO v_relkind
    FROM pg_class c
    JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname = 'public' AND c.relname = 'streams';

    IF v_relkind IN ('r', 'p') THEN
        ALTER TABLE public.streams ADD COLUMN IF NOT EXISTS thumbnail_url TEXT;
        ALTER TABLE public.streams ADD COLUMN IF NOT EXISTS welcome_message TEXT;
        ALTER TABLE public.streams ADD COLUMN IF NOT EXISTS room_type TEXT DEFAULT 'solo';
        ALTER TABLE public.streams ADD COLUMN IF NOT EXISTS room_status TEXT;
        ALTER TABLE public.streams ADD COLUMN IF NOT EXISTS together_slots INTEGER DEFAULT 4;
        ALTER TABLE public.streams ADD COLUMN IF NOT EXISTS viewer_count INTEGER DEFAULT 1;
        ALTER TABLE public.streams ADD COLUMN IF NOT EXISTS likes_count INTEGER DEFAULT 0;

        ALTER TABLE public.streams REPLICA IDENTITY FULL;
        ALTER TABLE public.streams ENABLE ROW LEVEL SECURITY;

        DROP POLICY IF EXISTS "streams_public_select" ON public.streams;
        DROP POLICY IF EXISTS "Anyone can view streams" ON public.streams;
        CREATE POLICY "streams_public_select"
            ON public.streams
            FOR SELECT
            TO anon, authenticated
            USING (true);

        DROP POLICY IF EXISTS "streams_owner_insert" ON public.streams;
        CREATE POLICY "streams_owner_insert"
            ON public.streams
            FOR INSERT
            TO authenticated
            WITH CHECK (
                auth.uid() = user_id
                OR EXISTS (
                    SELECT 1 FROM public.profiles p
                    WHERE p.id = streams.user_id AND p.user_id = auth.uid()
                )
            );

        DROP POLICY IF EXISTS "streams_owner_update" ON public.streams;
        CREATE POLICY "streams_owner_update"
            ON public.streams
            FOR UPDATE
            TO authenticated
            USING (
                auth.uid() = user_id
                OR EXISTS (
                    SELECT 1 FROM public.profiles p
                    WHERE p.id = streams.user_id AND p.user_id = auth.uid()
                )
            )
            WITH CHECK (
                auth.uid() = user_id
                OR EXISTS (
                    SELECT 1 FROM public.profiles p
                    WHERE p.id = streams.user_id AND p.user_id = auth.uid()
                )
            );

        DROP POLICY IF EXISTS "streams_owner_delete" ON public.streams;
        CREATE POLICY "streams_owner_delete"
            ON public.streams
            FOR DELETE
            TO authenticated
            USING (
                auth.uid() = user_id
                OR EXISTS (
                    SELECT 1 FROM public.profiles p
                    WHERE p.id = streams.user_id AND p.user_id = auth.uid()
                )
            );
    END IF;
END $$;

-- 3. Add base tables (`streams`, and `live_streams` only if base table) to `supabase_realtime`
DO $$
DECLARE
    v_relkind "char";
BEGIN
    IF EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'supabase_realtime') THEN
        SELECT c.relkind INTO v_relkind
        FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public' AND c.relname = 'streams';

        IF v_relkind IN ('r', 'p') AND NOT EXISTS (
            SELECT 1 FROM pg_publication_tables
            WHERE pubname = 'supabase_realtime' AND schemaname = 'public' AND tablename = 'streams'
        ) THEN
            ALTER PUBLICATION supabase_realtime ADD TABLE public.streams;
        END IF;

        SELECT c.relkind INTO v_relkind
        FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public' AND c.relname = 'live_streams';

        IF v_relkind IN ('r', 'p') AND NOT EXISTS (
            SELECT 1 FROM pg_publication_tables
            WHERE pubname = 'supabase_realtime' AND schemaname = 'public' AND tablename = 'live_streams'
        ) THEN
            ALTER PUBLICATION supabase_realtime ADD TABLE public.live_streams;
        END IF;
    END IF;
END $$;

-- 4. Verification output
SELECT 'realtime_tables' AS check_type, tablename AS detail
FROM pg_publication_tables
WHERE pubname = 'supabase_realtime' AND tablename IN ('streams', 'live_streams')
UNION ALL
SELECT 'relation_types' AS check_type, c.relname || ' (' || CASE c.relkind WHEN 'r' THEN 'table' WHEN 'v' THEN 'view' ELSE c.relkind::text END || ')' AS detail
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public' AND c.relname IN ('streams', 'live_streams')
UNION ALL
SELECT 'streams_policies' AS check_type, policyname || ' [' || cmd || ']' AS detail
FROM pg_policies
WHERE schemaname = 'public' AND tablename = 'streams';
