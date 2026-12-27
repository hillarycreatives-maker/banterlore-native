BEGIN;
CREATE OR REPLACE FUNCTION public.badge_submit_identity_application(p_legal_name text, p_date_of_birth date, p_handle text, p_document_type text, p_document_key text, p_document_sha256 text)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE v_uid uuid:=auth.uid();v_profile public.profiles%ROWTYPE;v_payment_name text;v_match boolean:=false;v_id uuid;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF NULLIF(trim(COALESCE(p_legal_name,'')),'') IS NULL OR NULLIF(trim(COALESCE(p_handle,'')),'') IS NULL THEN RAISE EXCEPTION 'Legal name and handle are required'; END IF;
  IF p_date_of_birth IS NULL OR p_date_of_birth>(current_date-interval '18 years')::date THEN RAISE EXCEPTION 'Verification badge identity review is restricted to people aged 18 or older'; END IF;
  IF p_document_type NOT IN ('national_id','passport','drivers_license') THEN RAISE EXCEPTION 'Invalid identity document type'; END IF;
  IF p_document_key NOT LIKE ('identity-documents/'||v_uid::text||'/%') OR p_document_key LIKE '%..%' THEN RAISE EXCEPTION 'Identity document key is not owned by this account'; END IF;
  IF p_document_sha256 !~ '^[a-fA-F0-9]{64}$' THEN RAISE EXCEPTION 'Invalid document digest'; END IF;
  SELECT * INTO v_profile FROM public.profiles WHERE user_id=v_uid FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Profile not found'; END IF;
  IF v_profile.username IS DISTINCT FROM p_handle THEN RAISE EXCEPTION 'Handle changed while identity application was prepared'; END IF;
  IF v_profile.date_of_birth IS DISTINCT FROM p_date_of_birth THEN RAISE EXCEPTION 'Date of birth must match the BanterLore profile'; END IF;
  IF EXISTS(SELECT 1 FROM public.badge_identity_applications WHERE user_id=v_uid AND status IN ('pending','under_review')) THEN
    RAISE EXCEPTION 'You already have an identity application awaiting review';
  END IF;
  IF NOT EXISTS (
    SELECT 1 FROM public.badge_purchase_orders
    WHERE user_id=v_uid AND status='paid_pending_identity'
  ) THEN
    RAISE EXCEPTION 'A successful badge payment must be confirmed before identity documents can be submitted';
  END IF;
  SELECT payment_legal_name INTO v_payment_name FROM public.badge_purchase_orders
  WHERE user_id=v_uid AND status='paid_pending_identity' ORDER BY paid_at DESC LIMIT 1;
  IF v_payment_name IS NOT NULL THEN
    v_match:=lower(regexp_replace(trim(v_payment_name),'[[:space:]]+','','g'))=lower(regexp_replace(trim(p_legal_name),'[[:space:]]+','','g'));
  END IF;
  INSERT INTO public.badge_identity_applications(
    user_id,legal_name,date_of_birth,handle_at_submission,payment_name,payment_name_match,
    id_document_type,id_document_key,id_document_sha256,status
  ) VALUES(v_uid,trim(p_legal_name),p_date_of_birth,p_handle,v_payment_name,v_match,p_document_type,p_document_key,lower(p_document_sha256),'pending')
  RETURNING id INTO v_id;
  RETURN jsonb_build_object('success',true,'application_id',v_id,'status','pending','payment_name_match',v_match);
END;
$function$

REVOKE ALL ON FUNCTION public.badge_submit_identity_application(text,date,text,text,text,text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.badge_submit_identity_application(text,date,text,text,text,text) TO authenticated;
COMMIT;