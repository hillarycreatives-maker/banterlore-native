-- Close exposed SECURITY DEFINER RPCs that have no public client use.
-- has_role previously allowed anonymous and signed-in callers to probe any user's
-- role. Limit the answer to the caller's own role or an authorized platform admin.
CREATE OR REPLACE FUNCTION public.has_role(_user_id uuid, _role public.app_role)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path TO 'public'
AS $function$
  SELECT auth.uid() IS NOT NULL
     AND (_user_id = auth.uid() OR public.is_platform_admin())
     AND EXISTS (
       SELECT 1
       FROM public.user_roles
       WHERE user_id = _user_id
         AND role = _role
     );
$function$;

REVOKE EXECUTE ON FUNCTION public.has_role(uuid, public.app_role)
  FROM PUBLIC, anon;

-- Internal notification insertion helper: only database-owned trigger/function
-- code should call it. Public direct invocation would permit forged notifications.
REVOKE EXECUTE ON FUNCTION public.insert_social_alert(
  uuid, uuid, text, text, text, text, text, text
) FROM PUBLIC, anon, authenticated;

-- This legacy profile trigger function is not attached to any active table trigger.
-- Remove its stale client-facing grant rather than leaving a dead RPC surface.
REVOKE EXECUTE ON FUNCTION public.enforce_profile_update_rules()
  FROM PUBLIC, anon, authenticated;
