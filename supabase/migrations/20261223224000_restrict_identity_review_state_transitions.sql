BEGIN;
CREATE OR REPLACE FUNCTION public.badge_admin_review_identity(p_application_id uuid, p_decision text, p_notes text DEFAULT NULL::text)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE v_app public.badge_identity_applications%ROWTYPE;v_order public.badge_purchase_orders%ROWTYPE;v_period_end timestamptz;v_manual_payment_check boolean:=false;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN RAISE EXCEPTION 'Platform admin privileges required' USING ERRCODE='42501'; END IF;
  IF p_decision NOT IN ('approved','rejected','resubmission_required') THEN RAISE EXCEPTION 'Invalid review decision'; END IF;
  SELECT * INTO v_app FROM public.badge_identity_applications WHERE id=p_application_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Identity application not found'; END IF;
  IF v_app.status NOT IN ('pending','under_review') THEN
    RAISE EXCEPTION 'Only pending identity applications can be reviewed';
  END IF;
  IF p_decision='approved' THEN
    SELECT * INTO v_order FROM public.badge_purchase_orders WHERE user_id=v_app.user_id AND status='paid_pending_identity'
      ORDER BY paid_at DESC LIMIT 1 FOR UPDATE;
    IF FOUND THEN
      IF v_order.payment_legal_name IS NOT NULL THEN
        IF lower(regexp_replace(trim(v_app.legal_name),'[[:space:]]+','','g')) <>
           lower(regexp_replace(trim(v_order.payment_legal_name),'[[:space:]]+','','g')) THEN
          IF NULLIF(trim(COALESCE(p_notes,'')),'') IS NULL THEN
            RAISE EXCEPTION 'Legal name does not match payment identity. A documented manual payment-identity check is required to override.';
          END IF;
          v_manual_payment_check:=true;
        END IF;
      ELSE
        IF NULLIF(trim(COALESCE(p_notes,'')),'') IS NULL THEN
          RAISE EXCEPTION 'Paystack did not return a payer name. Add notes confirming the manual payment-identity check before approval.';
        END IF;
        v_manual_payment_check:=true;
      END IF;
    END IF;
  END IF;
  UPDATE public.badge_identity_applications SET status=p_decision,reviewer_id=auth.uid(),reviewer_notes=p_notes,
    payment_identity_verified_by_admin=CASE WHEN p_decision='approved' AND v_manual_payment_check THEN true ELSE payment_identity_verified_by_admin END,
    payment_name_match=CASE WHEN p_decision='approved' AND v_manual_payment_check THEN true ELSE payment_name_match END,
    reviewed_at=now(),updated_at=now()
  WHERE id=p_application_id;
  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(auth.uid(),v_app.user_id,'identity_'||p_decision,'badge_identity_application',p_application_id,
    jsonb_build_object('notes',p_notes,'manual_payment_identity_check',v_manual_payment_check));
  IF p_decision='approved' AND v_order.id IS NOT NULL THEN
    SELECT current_period_end INTO v_period_end FROM public.badge_subscriptions WHERE order_id=v_order.id LIMIT 1;
    INSERT INTO public.verification_badges(user_id,badge_type,granted_by,granted_at,meets_criteria,notes,entitlement_type,expires_at,purchase_order_id)
    VALUES(v_app.user_id,'verified',auth.uid(),now(),true,
      CASE WHEN v_order.plan='permanent' THEN 'Permanent paid verification; identity approved' ELSE 'Monthly paid verification; identity approved' END,
      CASE WHEN v_order.plan='permanent' THEN 'permanent' ELSE 'monthly' END,
      CASE WHEN v_order.plan='permanent' THEN NULL ELSE COALESCE(v_period_end,now()+interval '1 month') END,v_order.id)
    ON CONFLICT(user_id) DO UPDATE SET badge_type='verified',granted_by=auth.uid(),granted_at=now(),
      meets_criteria=true,notes=EXCLUDED.notes,entitlement_type=EXCLUDED.entitlement_type,
      expires_at=EXCLUDED.expires_at,purchase_order_id=EXCLUDED.purchase_order_id;
    UPDATE public.badge_purchase_orders SET status='active',updated_at=now() WHERE id=v_order.id;
    PERFORM set_config('app.bypass_profile_guard','on',true);
    UPDATE public.profiles SET is_verified=true,verified_legal_name=v_app.legal_name,verified_at=now()
    WHERE user_id=v_app.user_id;
    IF v_order.plan='monthly' THEN
      UPDATE public.badge_subscriptions SET status='active',updated_at=now() WHERE order_id=v_order.id;
    ELSE
      INSERT INTO public.creator_onboarding_reviews(user_id,purchase_order_id,status,starts_at,ends_at)
      VALUES(v_app.user_id,v_order.id,'not_started',now(),now()+interval '30 days')
      ON CONFLICT(purchase_order_id) DO UPDATE SET
        status=CASE WHEN public.creator_onboarding_reviews.status='expired' THEN 'not_started' ELSE public.creator_onboarding_reviews.status END,
        starts_at=CASE WHEN public.creator_onboarding_reviews.status IN ('not_started','in_progress','expired') THEN now() ELSE public.creator_onboarding_reviews.starts_at END,
        ends_at=CASE WHEN public.creator_onboarding_reviews.status IN ('not_started','in_progress','expired') THEN now()+interval '30 days' ELSE public.creator_onboarding_reviews.ends_at END,
        updated_at=now();
    END IF;
  END IF;
  RETURN jsonb_build_object('success',true,'application_id',p_application_id,'status',p_decision,'badge_activated',p_decision='approved' AND v_order.id IS NOT NULL,'manual_payment_identity_check',v_manual_payment_check);
END;
$function$;
REVOKE ALL ON FUNCTION public.badge_admin_review_identity(uuid,text,text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.badge_admin_review_identity(uuid,text,text) TO authenticated;
COMMIT;