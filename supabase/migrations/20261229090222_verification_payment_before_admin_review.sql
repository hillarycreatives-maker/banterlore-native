
CREATE OR REPLACE FUNCTION public.enforce_badge_order_identity_precondition()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE
  v_app public.badge_identity_applications%ROWTYPE;
  v_username text;
BEGIN
  SELECT * INTO v_app
  FROM public.badge_identity_applications
  WHERE user_id = NEW.user_id
    AND requested_plan = NEW.plan
  ORDER BY submitted_at DESC
  LIMIT 1
  FOR UPDATE;

  IF NOT FOUND OR v_app.status NOT IN ('pending', 'under_review', 'approved') THEN
    RAISE EXCEPTION 'Submit identity documents for the selected plan before payment';
  END IF;

  SELECT username INTO v_username
  FROM public.profiles
  WHERE user_id = NEW.user_id;

  IF lower(COALESCE(v_username, '')) IS DISTINCT FROM public.badge_normalize_legal_username(v_app.legal_name) THEN
    RAISE EXCEPTION 'Username must still match the submitted legal identity before payment';
  END IF;

  RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION public.badge_create_purchase_order(
  p_plan text,
  p_renewal_channel text DEFAULT 'card'::text
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE
  v_uid uuid := auth.uid();
  v_dob date;
  v_order uuid;
  v_price numeric(12,2);
  v_inventory_limit integer;
  v_count integer;
  v_app public.badge_identity_applications%ROWTYPE;
  v_username text;
  v_plan_enabled boolean;
BEGIN
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  IF p_plan IS NULL OR p_renewal_channel IS NULL
     OR p_plan NOT IN ('permanent','monthly')
     OR p_renewal_channel NOT IN ('card','mpesa_manual') THEN
    RAISE EXCEPTION 'Invalid verification plan or payment channel';
  END IF;

  IF p_plan='permanent' AND p_renewal_channel<>'card' THEN
    RAISE EXCEPTION 'Permanent verification is a one-time card payment';
  END IF;

  SELECT date_of_birth INTO v_dob
  FROM public.profiles
  WHERE user_id=v_uid;

  IF v_dob IS NULL OR v_dob>(current_date-interval '18 years')::date THEN
    RETURN jsonb_build_object('success',false,'error','Verification is available only to people aged 18 or older');
  END IF;

  SELECT * INTO v_app
  FROM public.badge_identity_applications
  WHERE user_id=v_uid AND requested_plan=p_plan
  ORDER BY submitted_at DESC
  LIMIT 1
  FOR UPDATE;

  IF NOT FOUND OR v_app.status NOT IN ('pending','under_review','approved') THEN
    RETURN jsonb_build_object('success',false,'error','Submit your identity details and documents for the selected plan before purchasing');
  END IF;

  SELECT username INTO v_username
  FROM public.profiles
  WHERE user_id=v_uid;

  IF lower(COALESCE(v_username,'')) IS DISTINCT FROM public.badge_normalize_legal_username(v_app.legal_name) THEN
    RETURN jsonb_build_object('success',false,'error','Your username must match the submitted legal identity before payment');
  END IF;

  IF EXISTS (
    SELECT 1 FROM public.verification_badges
    WHERE user_id=v_uid AND entitlement_type='permanent'
  ) THEN
    RETURN jsonb_build_object('success',false,'error','A permanent verification badge is already active');
  END IF;

  IF p_plan='permanent' AND (
    EXISTS (
      SELECT 1 FROM public.badge_subscriptions
      WHERE user_id=v_uid AND status IN ('pending','active','past_due')
    )
    OR EXISTS (
      SELECT 1 FROM public.badge_purchase_orders
      WHERE user_id=v_uid AND plan='monthly'
        AND (
          status IN ('paid_pending_identity','active')
          OR (status IN ('pending','initialized') AND reserved_until>now())
        )
    )
  ) THEN
    RETURN jsonb_build_object('success',false,'error','Finish or cancel your monthly verification checkout before purchasing permanent verification');
  END IF;

  IF p_plan='monthly' AND EXISTS (
    SELECT 1 FROM public.badge_purchase_orders
    WHERE user_id=v_uid AND plan='permanent'
      AND (
        status IN ('paid_pending_identity','active')
        OR (status IN ('pending','initialized') AND reserved_until>now())
      )
  ) THEN
    RETURN jsonb_build_object('success',false,'error','Finish or cancel your permanent verification checkout before purchasing monthly verification');
  END IF;

  IF p_plan='permanent' THEN
    SELECT permanent_price_kes, permanent_inventory_limit, permanent_enabled
    INTO v_price, v_inventory_limit, v_plan_enabled
    FROM public.badge_pricing_settings
    WHERE id=true;

    IF NOT COALESCE(v_plan_enabled,false) OR v_price IS NULL THEN
      RETURN jsonb_build_object('success',false,'error','Permanent verification is currently unavailable');
    END IF;

    PERFORM pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));

    SELECT count(*) INTO v_count
    FROM public.badge_purchase_orders
    WHERE plan='permanent' AND (
      status IN ('paid_pending_identity','active')
      OR (status IN ('pending','initialized') AND reserved_until>now())
    );

    IF v_count>=COALESCE(v_inventory_limit,1000) THEN
      RETURN jsonb_build_object('success',false,'error','All permanent verification badges have been sold or reserved');
    END IF;

    IF EXISTS (
      SELECT 1 FROM public.badge_purchase_orders
      WHERE user_id=v_uid AND plan='permanent'
        AND status IN ('pending','initialized','paid_pending_identity','active')
        AND (reserved_until>now() OR status IN ('paid_pending_identity','active'))
    ) THEN
      RETURN jsonb_build_object('success',false,'error','You already have a permanent badge purchase in progress');
    END IF;
  ELSE
    SELECT monthly_price_kes, monthly_enabled
    INTO v_price, v_plan_enabled
    FROM public.badge_pricing_settings
    WHERE id=true;

    IF NOT COALESCE(v_plan_enabled,false) OR v_price IS NULL THEN
      RETURN jsonb_build_object('success',false,'error','Monthly verification is currently unavailable');
    END IF;

    IF EXISTS (
      SELECT 1 FROM public.badge_subscriptions
      WHERE user_id=v_uid AND status IN ('pending','active','past_due')
    ) THEN
      RETURN jsonb_build_object('success',false,'error','You already have an active or pending monthly subscription');
    END IF;
  END IF;

  INSERT INTO public.badge_purchase_orders(
    user_id,plan,amount_kes,currency,status,reserved_until,renewal_channel
  )
  VALUES(
    v_uid,p_plan,v_price,'KES','pending',now()+interval '30 minutes',p_renewal_channel
  )
  RETURNING id INTO v_order;

  RETURN jsonb_build_object(
    'success',true,'order_id',v_order,'plan',p_plan,
    'amount_kes',v_price,'currency','KES','renewal_channel',p_renewal_channel
  );
END;
$function$;

CREATE OR REPLACE FUNCTION public.badge_admin_review_identity(
  p_application_id uuid,
  p_decision text,
  p_notes text DEFAULT NULL::text
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE
  v_app public.badge_identity_applications%ROWTYPE;
  v_order public.badge_purchase_orders%ROWTYPE;
  v_subscription public.badge_subscriptions%ROWTYPE;
  v_period_end timestamptz;
  v_badge_activated boolean := false;
  v_payment_identity_pending boolean := false;
  v_payment_required boolean := false;
BEGIN
  IF auth.uid() IS NULL OR NOT public.is_platform_admin() THEN
    RAISE EXCEPTION 'Platform administrator privileges required' USING ERRCODE='42501';
  END IF;

  IF p_decision NOT IN ('approved','rejected','resubmission_required') THEN
    RAISE EXCEPTION 'Invalid identity review decision';
  END IF;

  SELECT * INTO v_app
  FROM public.badge_identity_applications
  WHERE id=p_application_id
  FOR UPDATE;

  IF NOT FOUND OR v_app.status NOT IN ('pending','under_review') THEN
    RAISE EXCEPTION 'Only pending identity applications can be reviewed';
  END IF;

  IF p_decision='approved' THEN
    IF v_app.requested_plan NOT IN ('permanent','monthly')
       OR public.badge_normalize_legal_username(v_app.legal_name) IS DISTINCT FROM lower(v_app.handle_at_submission) THEN
      RAISE EXCEPTION 'Identity name and submitted username do not match';
    END IF;

    IF NOT EXISTS (
      SELECT 1 FROM public.profiles
      WHERE user_id=v_app.user_id
        AND lower(username)=lower(v_app.handle_at_submission)
    ) THEN
      RAISE EXCEPTION 'The submitted legal-name username no longer matches the profile';
    END IF;
  ELSIF p_decision='rejected' THEN
    IF EXISTS (
      SELECT 1 FROM public.badge_purchase_orders
      WHERE user_id=v_app.user_id AND plan=v_app.requested_plan AND status='paid_pending_identity'
    ) THEN
      RAISE EXCEPTION 'A paid verification order must be refunded through the admin rejection-and-refund action before rejecting identity';
    END IF;

    IF EXISTS (
      SELECT 1 FROM public.badge_purchase_orders
      WHERE user_id=v_app.user_id AND plan=v_app.requested_plan AND status='refund_failed'
    ) THEN
      RAISE EXCEPTION 'The badge payment refund failed. Resolve the refund before rejecting this identity application';
    END IF;

    IF EXISTS (
      SELECT 1 FROM public.badge_purchase_orders
      WHERE user_id=v_app.user_id AND plan=v_app.requested_plan AND status='active'
    ) THEN
      RAISE EXCEPTION 'An active verification badge cannot be rejected through identity review';
    END IF;
  END IF;

  UPDATE public.badge_identity_applications
  SET status=p_decision,
      reviewer_id=auth.uid(),
      reviewer_notes=NULLIF(trim(COALESCE(p_notes,'')),''),
      reviewed_at=now(),
      updated_at=now()
  WHERE id=p_application_id;

  IF p_decision='approved' THEN
    PERFORM set_config('app.bypass_profile_guard','on',true);
    UPDATE public.profiles
    SET verified_legal_name=v_app.legal_name
    WHERE user_id=v_app.user_id;

    SELECT * INTO v_order
    FROM public.badge_purchase_orders
    WHERE user_id=v_app.user_id
      AND plan=v_app.requested_plan
      AND status='paid_pending_identity'
    ORDER BY paid_at DESC NULLS LAST, created_at DESC
    LIMIT 1
    FOR UPDATE;

    IF FOUND THEN
      IF COALESCE(v_app.payment_name_match,false)
         OR COALESCE(v_app.payment_identity_verified_by_admin,false) THEN

        IF v_order.plan='monthly' THEN
          SELECT * INTO v_subscription
          FROM public.badge_subscriptions
          WHERE order_id=v_order.id AND user_id=v_order.user_id
          FOR UPDATE;

          IF NOT FOUND THEN
            RAISE EXCEPTION 'Monthly subscription record is missing for the paid verification order';
          END IF;

          v_period_end := COALESCE(v_subscription.current_period_end, now()+interval '1 month');
        END IF;

        INSERT INTO public.verification_badges(
          user_id,badge_type,granted_by,granted_at,meets_criteria,notes,
          entitlement_type,expires_at,purchase_order_id
        ) VALUES (
          v_order.user_id,
          'verified',
          auth.uid(),
          now(),
          true,
          CASE WHEN v_order.plan='permanent'
            THEN 'Permanent paid verification; identity and payment identity approved'
            ELSE 'Monthly paid verification; identity and payment identity approved'
          END,
          v_order.plan,
          CASE WHEN v_order.plan='permanent' THEN NULL ELSE v_period_end END,
          v_order.id
        )
        ON CONFLICT(user_id) DO UPDATE SET
          badge_type='verified',
          granted_by=auth.uid(),
          granted_at=now(),
          meets_criteria=true,
          notes=EXCLUDED.notes,
          entitlement_type=EXCLUDED.entitlement_type,
          expires_at=EXCLUDED.expires_at,
          purchase_order_id=EXCLUDED.purchase_order_id;

        UPDATE public.badge_purchase_orders
        SET status='active',updated_at=now()
        WHERE id=v_order.id;

        PERFORM set_config('app.bypass_profile_guard','on',true);
        UPDATE public.profiles
        SET is_verified=true,
            verified_legal_name=v_app.legal_name,
            verified_at=now()
        WHERE user_id=v_order.user_id;

        IF v_order.plan='monthly' THEN
          UPDATE public.badge_subscriptions
          SET status='active',updated_at=now()
          WHERE id=v_subscription.id;
        ELSE
          INSERT INTO public.creator_onboarding_reviews(
            user_id,purchase_order_id,status,starts_at,ends_at
          ) VALUES (
            v_order.user_id,v_order.id,'not_started',now(),now()+interval '30 days'
          )
          ON CONFLICT(purchase_order_id) DO NOTHING;
        END IF;

        v_badge_activated := true;
      ELSE
        v_payment_identity_pending := true;
      END IF;
    ELSE
      v_payment_required := true;
    END IF;
  END IF;

  INSERT INTO public.badge_admin_audit(
    actor_user_id,target_user_id,action,entity_type,entity_id,details
  ) VALUES (
    auth.uid(),v_app.user_id,'identity_'||p_decision,'badge_identity_application',p_application_id,
    jsonb_build_object(
      'notes',p_notes,
      'requested_plan',v_app.requested_plan,
      'payment_required_after_approval',v_payment_required,
      'badge_activated',v_badge_activated,
      'payment_identity_review_required',v_payment_identity_pending,
      'order_id',v_order.id
    )
  );

  RETURN jsonb_build_object(
    'success',true,
    'application_id',p_application_id,
    'status',p_decision,
    'badge_activated',v_badge_activated,
    'payment_required',v_payment_required,
    'payment_identity_review_required',v_payment_identity_pending,
    'order_id',v_order.id
  );
END;
$function$;
