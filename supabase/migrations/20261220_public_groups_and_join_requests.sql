-- ============================================================================
-- BanterLore Migration: Return All Groups to Public, Fix Defaults & RLS,
-- and Add Private Group Join Requests + Admin Approval Workflow
-- ============================================================================

-- 1. Unify group privacy defaults & return all existing groups to Public
DO $$
BEGIN
  IF to_regclass('public.groups') IS NOT NULL THEN
    ALTER TABLE public.groups
      ADD COLUMN IF NOT EXISTS is_public boolean NOT NULL DEFAULT true,
      ADD COLUMN IF NOT EXISTS is_private boolean NOT NULL DEFAULT false,
      ADD COLUMN IF NOT EXISTS require_admin_approval boolean NOT NULL DEFAULT false,
      ADD COLUMN IF NOT EXISTS who_can_send_messages text NOT NULL DEFAULT 'all',
      ADD COLUMN IF NOT EXISTS who_can_edit_group_info text NOT NULL DEFAULT 'all',
      ADD COLUMN IF NOT EXISTS who_can_add_members text NOT NULL DEFAULT 'all',
      ADD COLUMN IF NOT EXISTS slow_mode_seconds integer NOT NULL DEFAULT 0,
      ADD COLUMN IF NOT EXISTS invite_code text;

    ALTER TABLE public.groups
      ALTER COLUMN is_public SET DEFAULT true,
      ALTER COLUMN is_private SET DEFAULT false;

    -- Return ALL existing groups to Public
    UPDATE public.groups
    SET is_public = true,
        is_private = false,
        require_admin_approval = false;
  END IF;
END $$;

-- 2. Keep group_members policies compatible with both is_public and is_private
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
          SELECT 1 FROM public.groups g
          WHERE g.id = group_members.group_id
            AND (COALESCE(g.is_private, false) = false AND COALESCE(g.is_public, true) = true)
        )
        OR EXISTS (
          SELECT 1 FROM public.groups g
          WHERE g.id = group_members.group_id
            AND g.created_by = auth.uid()
        )
        OR EXISTS (
          SELECT 1 FROM public.group_members gm
          WHERE gm.group_id = group_members.group_id
            AND gm.user_id = auth.uid()
        )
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
            SELECT 1 FROM public.groups g
            WHERE g.id = group_members.group_id
              AND COALESCE(g.is_private, false) = false
              AND COALESCE(g.is_public, true) = true
          )
        )
        OR EXISTS (
          SELECT 1 FROM public.groups g
          WHERE g.id = group_members.group_id
            AND g.created_by = auth.uid()
        )
        OR EXISTS (
          SELECT 1 FROM public.group_members gm
          WHERE gm.group_id = group_members.group_id
            AND gm.user_id = auth.uid()
            AND gm.role = 'admin'
        )
      );
  END IF;
END $$;

-- 3. Ensure group_messages allows reading public history (and member reads for private)
--    and reliable inserts by any group member or creator
DO $$
BEGIN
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
          SELECT 1 FROM public.groups g
          WHERE g.id = group_messages.group_id
            AND COALESCE(g.is_private, false) = false
            AND COALESCE(g.is_public, true) = true
        )
        OR (
          auth.uid() IS NOT NULL AND (
            EXISTS (
              SELECT 1 FROM public.groups g
              WHERE g.id = group_messages.group_id
                AND g.created_by = auth.uid()
            )
            OR EXISTS (
              SELECT 1 FROM public.group_members gm
              WHERE gm.group_id = group_messages.group_id
                AND gm.user_id = auth.uid()
            )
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
            SELECT 1 FROM public.groups g
            WHERE g.id = group_messages.group_id
              AND g.created_by = auth.uid()
          )
          OR EXISTS (
            SELECT 1 FROM public.group_members gm
            JOIN public.groups g ON g.id = gm.group_id
            WHERE gm.group_id = group_messages.group_id
              AND gm.user_id = auth.uid()
              AND (
                COALESCE(g.who_can_send_messages, 'all') <> 'admins'
                OR gm.role = 'admin'
                OR g.created_by = auth.uid()
              )
          )
        )
      );
  END IF;
END $$;

-- 4. Private group join requests table + strict RLS + atomic approval RPC
CREATE TABLE IF NOT EXISTS public.group_join_requests (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  group_id uuid NOT NULL REFERENCES public.groups(id) ON DELETE CASCADE,
  user_id uuid NOT NULL,
  status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'approved', 'declined', 'rejected')),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (group_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_group_join_requests_group_status
  ON public.group_join_requests (group_id, status);
CREATE INDEX IF NOT EXISTS idx_group_join_requests_user
  ON public.group_join_requests (user_id);

ALTER TABLE public.group_join_requests ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "group_join_requests_select_own_or_admin" ON public.group_join_requests;
CREATE POLICY "group_join_requests_select_own_or_admin"
  ON public.group_join_requests FOR SELECT
  TO authenticated
  USING (
    user_id = auth.uid()
    OR EXISTS (
      SELECT 1 FROM public.groups g
      WHERE g.id = group_join_requests.group_id
        AND g.created_by = auth.uid()
    )
    OR EXISTS (
      SELECT 1 FROM public.group_members gm
      WHERE gm.group_id = group_join_requests.group_id
        AND gm.user_id = auth.uid()
        AND gm.role = 'admin'
    )
  );

DROP POLICY IF EXISTS "group_join_requests_insert_self" ON public.group_join_requests;
CREATE POLICY "group_join_requests_insert_self"
  ON public.group_join_requests FOR INSERT
  TO authenticated
  WITH CHECK (user_id = auth.uid());

DROP POLICY IF EXISTS "group_join_requests_update_admin" ON public.group_join_requests;
CREATE POLICY "group_join_requests_update_admin"
  ON public.group_join_requests FOR UPDATE
  TO authenticated
  USING (
    user_id = auth.uid()
    OR EXISTS (
      SELECT 1 FROM public.groups g
      WHERE g.id = group_join_requests.group_id
        AND g.created_by = auth.uid()
    )
    OR EXISTS (
      SELECT 1 FROM public.group_members gm
      WHERE gm.group_id = group_join_requests.group_id
        AND gm.user_id = auth.uid()
        AND gm.role = 'admin'
    )
  )
  WITH CHECK (
    user_id = auth.uid()
    OR EXISTS (
      SELECT 1 FROM public.groups g
      WHERE g.id = group_join_requests.group_id
        AND g.created_by = auth.uid()
    )
    OR EXISTS (
      SELECT 1 FROM public.group_members gm
      WHERE gm.group_id = group_join_requests.group_id
        AND gm.user_id = auth.uid()
        AND gm.role = 'admin'
    )
  );

DROP POLICY IF EXISTS "group_join_requests_delete_self_or_admin" ON public.group_join_requests;
CREATE POLICY "group_join_requests_delete_self_or_admin"
  ON public.group_join_requests FOR DELETE
  TO authenticated
  USING (
    user_id = auth.uid()
    OR EXISTS (
      SELECT 1 FROM public.groups g
      WHERE g.id = group_join_requests.group_id
        AND g.created_by = auth.uid()
    )
    OR EXISTS (
      SELECT 1 FROM public.group_members gm
      WHERE gm.group_id = group_join_requests.group_id
        AND gm.user_id = auth.uid()
        AND gm.role = 'admin'
    )
  );

CREATE OR REPLACE FUNCTION public.approve_group_join_request(p_request_id uuid)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_group_id uuid;
  v_user_id uuid;
  v_is_admin boolean := false;
BEGIN
  SELECT group_id, user_id
  INTO v_group_id, v_user_id
  FROM public.group_join_requests
  WHERE id = p_request_id;

  IF v_group_id IS NULL THEN
    RETURN false;
  END IF;

  SELECT (
    EXISTS (SELECT 1 FROM public.groups g WHERE g.id = v_group_id AND g.created_by = auth.uid())
    OR EXISTS (
      SELECT 1 FROM public.group_members gm
      WHERE gm.group_id = v_group_id AND gm.user_id = auth.uid() AND gm.role = 'admin'
    )
  ) INTO v_is_admin;

  IF NOT COALESCE(v_is_admin, false) THEN
    RAISE EXCEPTION 'Only group admins can approve join requests';
  END IF;

  INSERT INTO public.group_members (group_id, user_id, role)
  VALUES (v_group_id, v_user_id, 'member')
  ON CONFLICT DO NOTHING;

  UPDATE public.group_join_requests
  SET status = 'approved', updated_at = now()
  WHERE id = p_request_id;

  RETURN true;
END;
$$;

GRANT EXECUTE ON FUNCTION public.approve_group_join_request(uuid) TO authenticated;
