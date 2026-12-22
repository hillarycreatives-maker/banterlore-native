-- ============================================================================
-- BanterLore: Remove recursive group_members RLS and make public joins atomic
-- Safe to rerun. Does not change group UI or existing group membership data.
-- ============================================================================

BEGIN;

-- SECURITY DEFINER membership lookup avoids policies recursively querying
-- group_members while group_members itself is being evaluated by RLS.
CREATE OR REPLACE FUNCTION public.is_current_user_group_member(
  p_group_id uuid,
  p_required_role text DEFAULT NULL
)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
SET row_security = off
AS $$
  SELECT
    auth.uid() IS NOT NULL
    AND EXISTS (
      SELECT 1
      FROM public.group_members gm
      WHERE gm.group_id = p_group_id
        AND gm.user_id = auth.uid()
        AND (p_required_role IS NULL OR lower(COALESCE(gm.role, 'member')) = lower(p_required_role))
    );
$$;

REVOKE ALL ON FUNCTION public.is_current_user_group_member(uuid, text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_current_user_group_member(uuid, text) TO authenticated, anon;

DO $$
BEGIN
  IF to_regclass('public.group_members') IS NOT NULL
     AND to_regclass('public.groups') IS NOT NULL THEN
    ALTER TABLE public.group_members ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "group_members_select_members" ON public.group_members;
    DROP POLICY IF EXISTS "group_members_select_public_or_member" ON public.group_members;
    CREATE POLICY "group_members_select_public_or_member"
      ON public.group_members FOR SELECT
      TO anon, authenticated
      USING (
        (auth.uid() IS NOT NULL AND user_id = auth.uid())
        OR EXISTS (
          SELECT 1
          FROM public.groups g
          WHERE g.id = group_members.group_id
            AND COALESCE(g.is_private, false) = false
            AND COALESCE(g.is_public, true) = true
        )
        OR EXISTS (
          SELECT 1
          FROM public.groups g
          WHERE g.id = group_members.group_id
            AND g.created_by = auth.uid()
        )
        OR public.is_current_user_group_member(group_id, NULL)
      );

    DROP POLICY IF EXISTS "group_members_insert_authorized" ON public.group_members;
    DROP POLICY IF EXISTS "group_members_insert_public_or_admin" ON public.group_members;
    CREATE POLICY "group_members_insert_public_or_admin"
      ON public.group_members FOR INSERT
      TO authenticated
      WITH CHECK (
        (
          user_id = auth.uid()
          AND EXISTS (
            SELECT 1
            FROM public.groups g
            WHERE g.id = group_members.group_id
              AND COALESCE(g.is_private, false) = false
              AND COALESCE(g.is_public, true) = true
              AND COALESCE(g.require_admin_approval, false) = false
          )
        )
        OR EXISTS (
          SELECT 1
          FROM public.groups g
          WHERE g.id = group_members.group_id
            AND g.created_by = auth.uid()
        )
        OR public.is_current_user_group_member(group_id, 'admin')
      );
  END IF;

  IF to_regclass('public.group_messages') IS NOT NULL
     AND to_regclass('public.groups') IS NOT NULL THEN
    ALTER TABLE public.group_messages ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "group_messages_select_public_history" ON public.group_messages;
    DROP POLICY IF EXISTS "group_messages_select_access" ON public.group_messages;
    CREATE POLICY "group_messages_select_access"
      ON public.group_messages FOR SELECT
      TO anon, authenticated
      USING (
        EXISTS (
          SELECT 1
          FROM public.groups g
          WHERE g.id = group_messages.group_id
            AND COALESCE(g.is_private, false) = false
            AND COALESCE(g.is_public, true) = true
        )
        OR (
          auth.uid() IS NOT NULL
          AND (
            EXISTS (
              SELECT 1
              FROM public.groups g
              WHERE g.id = group_messages.group_id
                AND g.created_by = auth.uid()
            )
            OR public.is_current_user_group_member(group_id, NULL)
          )
        )
      );

    DROP POLICY IF EXISTS "group_messages_insert_member" ON public.group_messages;
    CREATE POLICY "group_messages_insert_member"
      ON public.group_messages FOR INSERT
      TO authenticated
      WITH CHECK (
        sender_id = auth.uid()
        AND (
          EXISTS (
            SELECT 1
            FROM public.groups g
            WHERE g.id = group_messages.group_id
              AND g.created_by = auth.uid()
          )
          OR (
            public.is_current_user_group_member(group_id, NULL)
            AND EXISTS (
              SELECT 1
              FROM public.groups g
              WHERE g.id = group_messages.group_id
                AND (
                  COALESCE(g.who_can_send_messages, 'all') <> 'admins'
                  OR public.is_current_user_group_member(group_messages.group_id, 'admin')
                )
            )
          )
        )
      );
  END IF;
END
$$;

-- Atomic, authenticated public-group join. This avoids relying on a client-side
-- INSERT policy to decide membership and prevents concurrent duplicate joins.
CREATE OR REPLACE FUNCTION public.join_public_group(p_group_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
SET row_security = off
AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_is_public boolean;
  v_is_private boolean;
  v_requires_approval boolean;
BEGIN
  IF v_uid IS NULL THEN
    RETURN jsonb_build_object('success', false, 'error', 'Authentication required');
  END IF;

  IF p_group_id IS NULL THEN
    RETURN jsonb_build_object('success', false, 'error', 'Invalid group');
  END IF;

  SELECT
    COALESCE(g.is_public, true),
    COALESCE(g.is_private, false),
    COALESCE(g.require_admin_approval, false)
  INTO v_is_public, v_is_private, v_requires_approval
  FROM public.groups g
  WHERE g.id = p_group_id;

  IF NOT FOUND THEN
    RETURN jsonb_build_object('success', false, 'error', 'Group not found');
  END IF;

  PERFORM pg_advisory_xact_lock(hashtext(p_group_id::text), hashtext(v_uid::text));

  IF EXISTS (
    SELECT 1
    FROM public.group_members gm
    WHERE gm.group_id = p_group_id
      AND gm.user_id = v_uid
  ) THEN
    RETURN jsonb_build_object('success', true, 'group_id', p_group_id, 'user_id', v_uid);
  END IF;

  IF NOT v_is_public OR v_is_private OR v_requires_approval THEN
    RETURN jsonb_build_object(
      'success', false,
      'requires_request', true,
      'error', 'This group requires an approved join request'
    );
  END IF;

  IF NOT EXISTS (
    SELECT 1
    FROM public.group_members gm
    WHERE gm.group_id = p_group_id
      AND gm.user_id = v_uid
  ) THEN
    INSERT INTO public.group_members (group_id, user_id, role)
    VALUES (p_group_id, v_uid, 'member')
    ON CONFLICT DO NOTHING;
  END IF;

  RETURN jsonb_build_object('success', true, 'group_id', p_group_id, 'user_id', v_uid);
END;
$$;

REVOKE ALL ON FUNCTION public.join_public_group(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.join_public_group(uuid) TO authenticated;

COMMIT;
