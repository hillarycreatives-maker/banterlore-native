CREATE OR REPLACE FUNCTION public.enforce_profile_update_rules()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO 'public','pg_temp'
AS $function$
DECLARE
  v_old jsonb:=to_jsonb(OLD);
  v_new jsonb:=to_jsonb(NEW);
BEGIN
  IF public.is_trusted_db_bypass()
     OR current_setting('app.bypass_profile_guard',true)='on' THEN
    RETURN NEW;
  END IF;
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501';
  END IF;
  IF public.is_platform_admin() THEN
    RETURN NEW;
  END IF;
  IF (v_new->>'id') IS DISTINCT FROM (v_old->>'id')
     OR (v_new->>'user_id') IS DISTINCT FROM (v_old->>'user_id')
     OR (v_new->>'created_at') IS DISTINCT FROM (v_old->>'created_at')
     OR (v_new->>'date_of_birth') IS DISTINCT FROM (v_old->>'date_of_birth')
     OR (v_new->>'is_verified') IS DISTINCT FROM (v_old->>'is_verified')
     OR (v_new->>'verified_legal_name') IS DISTINCT FROM (v_old->>'verified_legal_name')
     OR (v_new->>'verified_at') IS DISTINCT FROM (v_old->>'verified_at')
     OR (v_new->>'name_last_changed_at') IS DISTINCT FROM (v_old->>'name_last_changed_at')
     OR (v_new->>'device_token') IS DISTINCT FROM (v_old->>'device_token')
     OR (v_new->>'device_hash') IS DISTINCT FROM (v_old->>'device_hash') THEN
    RAISE EXCEPTION 'Protected profile identity or verification fields cannot be modified directly' USING ERRCODE='42501';
  END IF;
  IF COALESCE(OLD.is_verified,false)=true
     AND lower(trim(COALESCE(NEW.username,''))) IS DISTINCT FROM lower(trim(COALESCE(OLD.username,''))) THEN
    RAISE EXCEPTION 'Verified accounts cannot change their @handle.' USING ERRCODE='42501';
  END IF;
  IF COALESCE(OLD.is_verified,false)=true
     AND OLD.verified_legal_name IS NOT NULL
     AND trim(OLD.verified_legal_name)<>''
     AND lower(trim(COALESCE(NEW.display_name,''))) IS DISTINCT FROM lower(trim(OLD.verified_legal_name)) THEN
    NEW.is_verified:=false;
    NEW.verified_at:=NULL;
    IF to_regclass('public.verification_badges') IS NOT NULL THEN
      DELETE FROM public.verification_badges WHERE user_id=OLD.user_id;
    END IF;
  END IF;
  RETURN NEW;
END;
$function$;