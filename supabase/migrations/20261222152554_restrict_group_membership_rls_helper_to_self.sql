BEGIN;

CREATE OR REPLACE FUNCTION public.is_group_member(p_group_id uuid, p_user_id uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $function$
  SELECT p_user_id IS NOT NULL
     AND p_group_id IS NOT NULL
     AND p_user_id = auth.uid()
     AND EXISTS (
       SELECT 1 FROM public.group_members gm
       WHERE gm.group_id = p_group_id AND gm.user_id = auth.uid()
     );
$function$;

REVOKE ALL ON FUNCTION public.is_group_member(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.is_group_member(uuid, uuid) TO authenticated;

DROP POLICY IF EXISTS group_members_select_public_or_member ON public.group_members;
DROP POLICY IF EXISTS group_members_select_public_or_self ON public.group_members;
DROP POLICY IF EXISTS group_members_select_member ON public.group_members;

CREATE POLICY group_members_select_public_or_self ON public.group_members
FOR SELECT TO anon, authenticated
USING (
  (auth.uid() IS NOT NULL AND user_id = auth.uid())
  OR EXISTS (
    SELECT 1 FROM public.groups g
    WHERE g.id = group_members.group_id
      AND COALESCE(g.is_private, false) = false
      AND COALESCE(g.is_public, true) = true
  )
);

CREATE POLICY group_members_select_member ON public.group_members
FOR SELECT TO authenticated
USING (public.is_group_member(group_id, auth.uid()));

COMMIT;