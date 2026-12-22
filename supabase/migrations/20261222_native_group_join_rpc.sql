-- BanterLore: reliable authenticated join for public groups from the native app.
-- Uses the authenticated user ID and performs the membership write atomically.
-- Private groups continue to use group_join_requests and admin approval.

CREATE OR REPLACE FUNCTION public.join_public_group(p_group_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_group public.groups%ROWTYPE;
  v_profile_id uuid;
BEGIN
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required';
  END IF;

  IF p_group_id IS NULL THEN
    RAISE EXCEPTION 'Invalid group';
  END IF;

  SELECT *
    INTO v_group
    FROM public.groups
   WHERE id = p_group_id
   FOR UPDATE;

  IF NOT FOUND THEN
    RAISE EXCEPTION 'Group not found';
  END IF;

  IF COALESCE(v_group.is_private, false) = true
     OR COALESCE(v_group.is_public, true) = false THEN
    RAISE EXCEPTION 'This group is private. Send a join request instead.';
  END IF;

  SELECT id
    INTO v_profile_id
    FROM public.profiles
   WHERE user_id = v_uid
   LIMIT 1;

  IF v_group.created_by = v_uid
     OR EXISTS (
       SELECT 1
         FROM public.group_members gm
        WHERE gm.group_id = p_group_id
          AND gm.user_id IN (v_uid, v_profile_id)
     ) THEN
    RETURN jsonb_build_object('success', true, 'already_member', true, 'group_id', p_group_id);
  END IF;

  INSERT INTO public.group_members (group_id, user_id, role, is_admin)
  VALUES (p_group_id, v_uid, 'member', false)
  ON CONFLICT (group_id, user_id) DO NOTHING;

  RETURN jsonb_build_object('success', true, 'already_member', false, 'group_id', p_group_id);
END;
$$;

REVOKE ALL ON FUNCTION public.join_public_group(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.join_public_group(uuid) TO authenticated;
