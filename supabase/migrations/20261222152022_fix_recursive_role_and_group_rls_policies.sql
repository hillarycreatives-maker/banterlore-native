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
     AND EXISTS (
       SELECT 1 FROM public.group_members gm
       WHERE gm.group_id = p_group_id AND gm.user_id = p_user_id
     );
$function$;
REVOKE ALL ON FUNCTION public.is_group_member(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.is_group_member(uuid, uuid) TO anon, authenticated;

ALTER FUNCTION public.is_banterlore_owner(text) SET search_path = '';
ALTER FUNCTION public.has_banterlore_role(text[]) SET search_path = '';
ALTER FUNCTION public.is_platform_admin() SET search_path = '';
ALTER FUNCTION public.is_group_admin(text) SET search_path = '';

DROP POLICY IF EXISTS admin_manage_user_roles ON public.user_roles;
CREATE POLICY admin_manage_user_roles ON public.user_roles FOR ALL TO authenticated
USING (auth.uid() IS NOT NULL AND public.is_platform_admin())
WITH CHECK (auth.uid() IS NOT NULL AND public.is_platform_admin());

DROP POLICY IF EXISTS admin_manage_burned_users ON public.burned_users;
CREATE POLICY admin_manage_burned_users ON public.burned_users FOR ALL TO authenticated
USING (auth.uid() IS NOT NULL AND public.is_platform_admin())
WITH CHECK (auth.uid() IS NOT NULL AND public.is_platform_admin());

DROP POLICY IF EXISTS admin_audit_logs_select_platform_admin ON public.admin_audit_logs;
CREATE POLICY admin_audit_logs_select_platform_admin ON public.admin_audit_logs
FOR SELECT TO authenticated USING (auth.uid() IS NOT NULL AND public.is_platform_admin());

DROP POLICY IF EXISTS invite_device_ledger_admin_read ON public.invite_device_ledger;
CREATE POLICY invite_device_ledger_admin_read ON public.invite_device_ledger
FOR SELECT TO authenticated USING (auth.uid() IS NOT NULL AND public.is_platform_admin());

DROP POLICY IF EXISTS group_members_select_public_or_member ON public.group_members;
CREATE POLICY group_members_select_public_or_member ON public.group_members
FOR SELECT TO anon, authenticated
USING (
  (auth.uid() IS NOT NULL AND user_id = auth.uid())
  OR EXISTS (
    SELECT 1 FROM public.groups g
    WHERE g.id = group_members.group_id
      AND COALESCE(g.is_private, false) = false
      AND COALESCE(g.is_public, true) = true
  )
  OR public.is_group_member(group_id, auth.uid())
);

DROP POLICY IF EXISTS group_members_insert_public_or_admin ON public.group_members;
CREATE POLICY group_members_insert_public_or_admin ON public.group_members
FOR INSERT TO authenticated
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
    WHERE g.id = group_members.group_id AND g.created_by = auth.uid()
  )
  OR public.is_group_admin(group_id::text)
);

DROP POLICY IF EXISTS group_join_requests_select_own_or_admin ON public.group_join_requests;
CREATE POLICY group_join_requests_select_own_or_admin ON public.group_join_requests
FOR SELECT TO authenticated
USING (
  user_id = auth.uid()
  OR EXISTS (
    SELECT 1 FROM public.groups g
    WHERE g.id = group_join_requests.group_id AND g.created_by = auth.uid()
  )
  OR public.is_group_admin(group_id::text)
);

DROP POLICY IF EXISTS group_join_requests_delete_self_or_admin ON public.group_join_requests;
CREATE POLICY group_join_requests_delete_self_or_admin ON public.group_join_requests
FOR DELETE TO authenticated
USING (
  user_id = auth.uid()
  OR EXISTS (
    SELECT 1 FROM public.groups g
    WHERE g.id = group_join_requests.group_id AND g.created_by = auth.uid()
  )
  OR public.is_group_admin(group_id::text)
);

DROP POLICY IF EXISTS group_join_requests_update_admin ON public.group_join_requests;
CREATE POLICY group_join_requests_update_admin ON public.group_join_requests
FOR UPDATE TO authenticated
USING (
  user_id = auth.uid()
  OR EXISTS (
    SELECT 1 FROM public.groups g
    WHERE g.id = group_join_requests.group_id AND g.created_by = auth.uid()
  )
  OR public.is_group_admin(group_id::text)
)
WITH CHECK (
  user_id = auth.uid()
  OR EXISTS (
    SELECT 1 FROM public.groups g
    WHERE g.id = group_join_requests.group_id AND g.created_by = auth.uid()
  )
  OR public.is_group_admin(group_id::text)
);

DROP POLICY IF EXISTS profile_views_owner_read ON public.profile_views;
CREATE POLICY profile_views_owner_read ON public.profile_views
FOR SELECT TO authenticated
USING (
  profile_user_id = auth.uid()
  OR EXISTS (
    SELECT 1 FROM public.profiles p
    WHERE (p.id = profile_views.profile_user_id OR p.user_id = profile_views.profile_user_id)
      AND p.user_id = auth.uid()
  )
  OR public.is_platform_admin()
);

DROP POLICY IF EXISTS video_events_owner_read ON public.video_view_events;
CREATE POLICY video_events_owner_read ON public.video_view_events
FOR SELECT TO authenticated
USING (
  owner_id = auth.uid()
  OR EXISTS (
    SELECT 1 FROM public.profiles p
    WHERE (p.id = video_view_events.owner_id OR p.user_id = video_view_events.owner_id)
      AND p.user_id = auth.uid()
  )
  OR public.is_platform_admin()
);

DROP POLICY IF EXISTS shop_orders_admin_manage ON public.shop_orders;
CREATE POLICY shop_orders_admin_manage ON public.shop_orders
FOR UPDATE TO authenticated
USING (public.is_platform_admin()) WITH CHECK (public.is_platform_admin());

DROP POLICY IF EXISTS shop_orders_select_own_or_admin ON public.shop_orders;
CREATE POLICY shop_orders_select_own_or_admin ON public.shop_orders
FOR SELECT TO authenticated
USING (user_id = auth.uid() OR public.is_platform_admin());

COMMIT;
