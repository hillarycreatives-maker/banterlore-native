-- ============================================================================
-- BanterLore: Reliable native public-group joining
-- Uses the authenticated user's auth.uid() as the canonical group_members user_id.
-- Legacy rows with is_private=false but is_public=false are treated as public,
-- matching the native group parser and the public-groups migration.
-- ============================================================================

BEGIN;

ALTER TABLE IF EXISTS public.groups
  ADD COLUMN IF NOT EXISTS is_private boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS is_public boolean NOT NULL DEFAULT true;

CREATE OR REPLACE FUNCTION public.join_public_group(p_group_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_profile_id uuid;
  v_is_private boolean;
  v_has_role boolean;
  v_rows integer := 0;
BEGIN
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  IF p_group_id IS NULL THEN
    RAISE EXCEPTION 'A valid group is required' USING ERRCODE = '22023';
  END IF;

  SELECT COALESCE(g.is_private, false)
    INTO v_is_private
  FROM public.groups g
  WHERE g.id = p_group_id
  FOR UPDATE;

  IF NOT FOUND THEN
    RAISE EXCEPTION 'Group not found' USING ERRCODE = 'P0002';
  END IF;

  IF v_is_private THEN
    RETURN jsonb_build_object('status', 'request_required');
  END IF;

  SELECT p.id
    INTO v_profile_id
  FROM public.profiles p
  WHERE p.user_id = v_uid
  LIMIT 1;

  IF EXISTS (
    SELECT 1
    FROM public.group_members gm
    WHERE gm.group_id = p_group_id
      AND (
        gm.user_id = v_uid
        OR (v_profile_id IS NOT NULL AND gm.user_id = v_profile_id)
      )
  ) THEN
    RETURN jsonb_build_object('status', 'already_member');
  END IF;

  -- Normalize legacy public rows whose is_public flag was never populated.
  UPDATE public.groups
  SET is_public = true
  WHERE id = p_group_id
    AND COALESCE(is_private, false) = false
    AND COALESCE(is_public, false) = false;

  SELECT EXISTS (
    SELECT 1
    FROM information_schema.columns
    WHERE table_schema = 'public'
      AND table_name = 'group_members'
      AND column_name = 'role'
  ) INTO v_has_role;

  IF v_has_role THEN
    EXECUTE
      'INSERT INTO public.group_members (group_id, user_id, role)
       VALUES ($1, $2, ''member'')
       ON CONFLICT DO NOTHING'
      USING p_group_id, v_uid;
  ELSE
    EXECUTE
      'INSERT INTO public.group_members (group_id, user_id)
       VALUES ($1, $2)
       ON CONFLICT DO NOTHING'
      USING p_group_id, v_uid;
  END IF;

  GET DIAGNOSTICS v_rows = ROW_COUNT;

  RETURN jsonb_build_object(
    'status', CASE WHEN v_rows > 0 THEN 'joined' ELSE 'already_member' END
  );
END;
$$;

REVOKE ALL ON FUNCTION public.join_public_group(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.join_public_group(uuid) TO authenticated;

-- Private-group requests also use an authenticated RPC so a missing or stale
-- client-side INSERT policy cannot silently make the Request to Join button fail.
CREATE TABLE IF NOT EXISTS public.group_join_requests (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  group_id uuid NOT NULL REFERENCES public.groups(id) ON DELETE CASCADE,
  user_id uuid NOT NULL,
  status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'approved', 'declined', 'rejected')),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (group_id, user_id)
);

CREATE OR REPLACE FUNCTION public.request_private_group_join(p_group_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $
DECLARE
  v_uid uuid := auth.uid();
  v_profile_id uuid;
  v_is_private boolean;
  v_status text;
BEGIN
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  SELECT COALESCE(g.is_private, false)
    INTO v_is_private
  FROM public.groups g
  WHERE g.id = p_group_id
  FOR UPDATE;

  IF NOT FOUND THEN
    RAISE EXCEPTION 'Group not found' USING ERRCODE = 'P0002';
  END IF;

  IF NOT v_is_private THEN
    RETURN jsonb_build_object('status', 'public_group');
  END IF;

  SELECT p.id INTO v_profile_id
  FROM public.profiles p
  WHERE p.user_id = v_uid
  LIMIT 1;

  IF EXISTS (
    SELECT 1 FROM public.group_members gm
    WHERE gm.group_id = p_group_id
      AND (gm.user_id = v_uid OR (v_profile_id IS NOT NULL AND gm.user_id = v_profile_id))
  ) THEN
    RETURN jsonb_build_object('status', 'already_member');
  END IF;

  SELECT r.status INTO v_status
  FROM public.group_join_requests r
  WHERE r.group_id = p_group_id AND r.user_id = v_uid
  FOR UPDATE;

  IF FOUND THEN
    IF v_status IN ('declined', 'rejected') THEN
      UPDATE public.group_join_requests
      SET status = 'pending', updated_at = now()
      WHERE group_id = p_group_id AND user_id = v_uid;
      v_status := 'pending';
    END IF;
  ELSE
    INSERT INTO public.group_join_requests (group_id, user_id, status)
    VALUES (p_group_id, v_uid, 'pending')
    RETURNING status INTO v_status;
  END IF;

  RETURN jsonb_build_object('status', COALESCE(v_status, 'pending'));
END;
$;

REVOKE ALL ON FUNCTION public.request_private_group_join(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.request_private_group_join(uuid) TO authenticated;

COMMIT;
