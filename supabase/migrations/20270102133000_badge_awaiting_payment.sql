-- Badge identity: Under review ONLY after successful payment.
-- Before payment an uploaded ID is 'awaiting_payment' (details saved,
-- resume/pay, replaceable ID, NOT in the admin queue). A verified
-- Paystack payment (badge_apply_verified_payment, called by the
-- paystack-badge-webhook) moves it to 'under_review'. Admin queue and
-- identity review accept paid 'under_review' applications only.
-- Hillary's unpaid permanent application (pending + initialized KES 5
-- order, ID kept) is reset to awaiting_payment below.

alter table public.badge_identity_applications
  drop constraint if exists badge_identity_applications_status_check;
alter table public.badge_identity_applications
  add constraint badge_identity_applications_status_check
  check (status = any (array['awaiting_payment','pending','under_review',
    'approved','rejected','resubmission_required']));

drop index if exists public.badge_identity_one_open_application;
create unique index badge_identity_one_open_application
  on public.badge_identity_applications (user_id)
  where status = any (array['awaiting_payment','pending','under_review',
    'resubmission_required']);
drop index if exists public.badge_identity_one_open_application_per_user;
create unique index badge_identity_one_open_application_per_user
  on public.badge_identity_applications (user_id)
  where status = any (array['awaiting_payment','pending','under_review']);

-- Reset unpaid applications: pending/under_review with no paid order
-- was never under review. ID document and order are untouched, so the
-- buyer can resume and pay. Paid rows become truly under_review.
update public.badge_identity_applications a
set status = 'awaiting_payment', updated_at = now()
where a.status in ('pending','under_review')
  and not exists (select 1 from public.badge_purchase_orders o
    where o.user_id = a.user_id
      and o.status in ('paid_pending_identity','active',
                       'refund_pending','refund_failed'));
update public.badge_identity_applications a
set status = 'under_review', updated_at = now()
where a.status = 'pending'
  and exists (select 1 from public.badge_purchase_orders o
    where o.user_id = a.user_id and o.status = 'paid_pending_identity');

CREATE OR REPLACE FUNCTION public.badge_submit_purchase_application(p_plan text, p_document_type text, p_document_key text, p_document_sha256 text, p_date_of_birth date DEFAULT NULL::date)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
declare
  v_uid uuid := auth.uid();
  v_profile public.profiles%rowtype;
  v_existing public.badge_identity_applications%rowtype;
  v_id uuid;
  v_dob date;
  v_paid boolean;
  v_new_status text;
  v_previous_key text;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if p_plan not in ('permanent','monthly') then
    raise exception 'Choose a valid verification plan';
  end if;
  if p_document_type not in ('national_id','passport','drivers_license') then
    raise exception 'Invalid identity document type';
  end if;
  if p_document_key not like ('identity-documents/' || v_uid::text || '/%')
     or p_document_key like '%..%' then
    raise exception 'Identity document key is not owned by this account';
  end if;
  if p_document_sha256 !~ '^[a-fA-F0-9]{64}$' then
    raise exception 'Invalid document digest';
  end if;

  perform pg_advisory_xact_lock(
    hashtextextended('banterlore_badge_purchase:' || v_uid::text, 0));

  if exists (select 1 from public.verification_badges
             where user_id = v_uid and status = 'active'
               and (expires_at is null or expires_at > now())) then
    return jsonb_build_object('success', false,
      'code', 'already_verified_active_badge',
      'error', 'You already have an active verification badge');
  end if;

  select * into v_profile from public.profiles where user_id = v_uid for update;
  if not found then raise exception 'Profile not found'; end if;
  if nullif(trim(coalesce(v_profile.username,'')),'') is null then
    return jsonb_build_object('success', false, 'code', 'username_required',
      'error', 'Set a username on your profile before applying for verification');
  end if;

  v_dob := coalesce(p_date_of_birth, v_profile.date_of_birth);
  if v_dob is null then
    return jsonb_build_object('success', false, 'code', 'date_of_birth_required',
      'error', 'Confirm your date of birth so we can check you are 18 or older');
  end if;
  if v_dob > (current_date - interval '18 years')::date then
    return jsonb_build_object('success', false, 'code', 'under_18',
      'error', 'Verification is available only to people aged 18 or older');
  end if;
  if v_profile.date_of_birth is distinct from v_dob then
    perform set_config('app.bypass_profile_guard','on',true);
    update public.profiles set date_of_birth = v_dob where user_id = v_uid;
  end if;

  select * into v_existing from public.badge_identity_applications
  where user_id = v_uid
    and status in ('awaiting_payment','pending','under_review',
                   'resubmission_required','approved')
  order by submitted_at desc limit 1 for update;

  -- Paid already (e.g. admin asked for a new ID after payment): a fresh
  -- upload goes straight back under review, never awaiting payment.
  v_paid := exists (select 1 from public.badge_purchase_orders
    where user_id = v_uid and status = 'paid_pending_identity');
  v_new_status := case when v_paid then 'under_review'
                       else 'awaiting_payment' end;

  if found and v_existing.status = 'approved' then
    -- Identity already approved (e.g. approved before payment in the
    -- legacy order): no new document needed, proceed to payment.
    return jsonb_build_object('success', true, 'idempotent', true,
      'application_id', v_existing.id, 'status', 'approved',
      'requested_plan', v_existing.requested_plan,
      'display_name', v_profile.display_name, 'username', v_profile.username,
      'next_action', 'pay');
  end if;

  if found and v_existing.status = 'under_review' then
    -- Paid and with an administrator: no new document, no second payment.
    if v_existing.id_document_sha256 = lower(p_document_sha256)
       and v_existing.requested_plan = p_plan then
      return jsonb_build_object('success', true, 'idempotent', true,
        'application_id', v_existing.id, 'status', 'under_review',
        'requested_plan', p_plan,
        'display_name', v_profile.display_name, 'username', v_profile.username,
        'next_action', 'wait_for_review');
    end if;
    return jsonb_build_object('success', false, 'code', 'already_under_review',
      'error', 'Your payment was received and your verification is already under review',
      'application_id', v_existing.id, 'status', 'under_review',
      'next_action', 'wait_for_review');
  end if;

  if found and v_existing.status in ('awaiting_payment','pending')
     and v_existing.id_document_sha256 = lower(p_document_sha256)
     and v_existing.requested_plan = p_plan and not v_paid then
    -- Same details re-sent before payment: resume payment, not review.
    if v_existing.status <> 'awaiting_payment' then
      update public.badge_identity_applications
      set status = 'awaiting_payment', updated_at = now()
      where id = v_existing.id;
    end if;
    return jsonb_build_object('success', true, 'idempotent', true,
      'application_id', v_existing.id, 'status', 'awaiting_payment',
      'requested_plan', p_plan,
      'display_name', v_profile.display_name, 'username', v_profile.username,
      'next_action', 'pay');
  end if;

  if found and v_paid and v_existing.requested_plan is distinct from p_plan then
    return jsonb_build_object('success', false, 'code', 'already_under_review',
      'error', 'Your payment was received for the selected plan and your verification is under review',
      'application_id', v_existing.id, 'status', v_existing.status,
      'next_action', 'wait_for_review');
  end if;
  if found then v_previous_key := v_existing.id_document_key; end if;

  if found then
    -- awaiting_payment (replace ID/plan before paying) or
    -- resubmission_required (admin asked for a new ID after payment).
    update public.badge_identity_applications set
      legal_name = null, date_of_birth = v_dob,
      handle_at_submission = lower(trim(v_profile.username)),
      display_name_at_submission = v_profile.display_name,
      username_at_submission = lower(trim(v_profile.username)),
      requested_plan = p_plan,
      payment_name = null, payment_name_match = false,
      payment_identity_verified_by_admin = false,
      id_document_type = p_document_type, id_document_key = p_document_key,
      id_document_sha256 = lower(p_document_sha256), status = v_new_status,
      reviewer_id = null, reviewer_notes = null, reviewed_at = null,
      submitted_at = now(), updated_at = now()
    where id = v_existing.id returning id into v_id;
  else
    insert into public.badge_identity_applications
      (user_id, legal_name, date_of_birth, handle_at_submission,
       display_name_at_submission, username_at_submission, requested_plan,
       payment_name, payment_name_match,
       id_document_type, id_document_key, id_document_sha256, status)
    values
      (v_uid, null, v_dob, lower(trim(v_profile.username)),
       v_profile.display_name, lower(trim(v_profile.username)), p_plan,
       null, false, p_document_type, p_document_key,
       lower(p_document_sha256), v_new_status)
    returning id into v_id;
  end if;

  insert into public.badge_admin_audit
    (actor_user_id, target_user_id, action, entity_type, entity_id, details)
  values (v_uid, v_uid, 'identity_application_submitted',
    'badge_identity_application', v_id,
    jsonb_build_object('requested_plan', p_plan,
      'document_type', p_document_type, 'flow', 'badge_awaiting_payment',
      'status', v_new_status,
      'paid', v_paid));

  return jsonb_build_object('success', true, 'application_id', v_id,
    'status', v_new_status,
    'requested_plan', p_plan,
    'display_name', v_profile.display_name, 'username', v_profile.username,
    'previous_document_key',
      case when v_previous_key is distinct from p_document_key
           then v_previous_key end,
    'next_action', case when v_paid then 'wait_for_review' else 'pay' end);
end $function$;

CREATE OR REPLACE FUNCTION public.badge_submit_identity_application(p_legal_name text, p_date_of_birth date, p_handle text, p_document_type text, p_document_key text, p_document_sha256 text, p_requested_plan text)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE
  v_uid uuid:=auth.uid();
  v_profile public.profiles%ROWTYPE;
  v_existing public.badge_identity_applications%ROWTYPE;
  v_id uuid;
  v_expected_username text;
  v_paid boolean;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_requested_plan NOT IN ('permanent','monthly') THEN RAISE EXCEPTION 'Choose a valid verification plan'; END IF;
  IF NULLIF(trim(COALESCE(p_legal_name,'')),'') IS NULL OR NULLIF(trim(COALESCE(p_handle,'')),'') IS NULL THEN
    RAISE EXCEPTION 'Full legal name and username are required';
  END IF;
  IF p_date_of_birth IS NULL OR p_date_of_birth>(current_date-interval '18 years')::date THEN
    RAISE EXCEPTION 'Identity verification is restricted to people aged 18 or older';
  END IF;
  IF p_document_type NOT IN ('national_id','passport','drivers_license') THEN RAISE EXCEPTION 'Invalid identity document type'; END IF;
  IF p_document_key NOT LIKE ('identity-documents/'||v_uid::text||'/%') OR p_document_key LIKE '%..%' THEN
    RAISE EXCEPTION 'Identity document key is not owned by this account';
  END IF;
  IF p_document_sha256 !~ '^[a-fA-F0-9]{64}$' THEN RAISE EXCEPTION 'Invalid document digest'; END IF;

  v_expected_username:=public.badge_normalize_legal_username(p_legal_name);
  IF length(v_expected_username)<3 OR length(v_expected_username)>30 THEN
    RAISE EXCEPTION 'Your legal name must produce a valid BanterLore username (3–30 letters, numbers, dots or underscores)';
  END IF;
  IF lower(trim(p_handle)) IS DISTINCT FROM v_expected_username THEN
    RAISE EXCEPTION 'Your BanterLore username must match the legal name on your identity document';
  END IF;

  SELECT * INTO v_profile FROM public.profiles WHERE user_id=v_uid FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Profile not found'; END IF;
  IF lower(COALESCE(v_profile.username,'')) IS DISTINCT FROM v_expected_username THEN
    RAISE EXCEPTION 'Update your username to the normalized legal name on your identity document before applying';
  END IF;
  IF v_profile.date_of_birth IS DISTINCT FROM p_date_of_birth THEN
    PERFORM set_config('app.bypass_profile_guard','on',true);
    UPDATE public.profiles SET date_of_birth=p_date_of_birth WHERE user_id=v_uid;
  END IF;

  SELECT * INTO v_existing FROM public.badge_identity_applications
  WHERE user_id=v_uid AND status IN ('awaiting_payment','pending','under_review','resubmission_required','approved')
  ORDER BY submitted_at DESC LIMIT 1 FOR UPDATE;
  IF FOUND AND v_existing.status='under_review' THEN
    RAISE EXCEPTION 'Your payment was received and your verification is already under review';
  END IF;
  IF FOUND AND v_existing.status='approved' THEN
    RAISE EXCEPTION 'Your identity is already approved. Continue to payment.';
  END IF;
  v_paid:=EXISTS(SELECT 1 FROM public.badge_purchase_orders
    WHERE user_id=v_uid AND status='paid_pending_identity');

  IF FOUND THEN
    UPDATE public.badge_identity_applications
    SET legal_name=trim(p_legal_name),date_of_birth=p_date_of_birth,
        handle_at_submission=v_expected_username,requested_plan=p_requested_plan,
        payment_name=NULL,payment_name_match=false,payment_identity_verified_by_admin=false,
        id_document_type=p_document_type,id_document_key=p_document_key,
        id_document_sha256=lower(p_document_sha256),status=CASE WHEN v_paid THEN 'under_review' ELSE 'awaiting_payment' END,
        reviewer_id=NULL,reviewer_notes=NULL,reviewed_at=NULL,
        submitted_at=now(),updated_at=now()
    WHERE id=v_existing.id RETURNING id INTO v_id;
  ELSE
    INSERT INTO public.badge_identity_applications(
      user_id,legal_name,date_of_birth,handle_at_submission,requested_plan,
      payment_name,payment_name_match,id_document_type,id_document_key,id_document_sha256,status
    ) VALUES(
      v_uid,trim(p_legal_name),p_date_of_birth,v_expected_username,p_requested_plan,
      NULL,false,p_document_type,p_document_key,lower(p_document_sha256),CASE WHEN v_paid THEN 'under_review' ELSE 'awaiting_payment' END
    ) RETURNING id INTO v_id;
  END IF;

  INSERT INTO public.badge_admin_audit(actor_user_id,target_user_id,action,entity_type,entity_id,details)
  VALUES(v_uid,v_uid,'identity_application_submitted','badge_identity_application',v_id,
    jsonb_build_object('requested_plan',p_requested_plan,'document_type',p_document_type));
  RETURN jsonb_build_object('success',true,'application_id',v_id,
    'status',CASE WHEN v_paid THEN 'under_review' ELSE 'awaiting_payment' END,
    'requested_plan',p_requested_plan,
    'next_action',CASE WHEN v_paid THEN 'wait_for_review' ELSE 'pay' END);
END;
$function$;

CREATE OR REPLACE FUNCTION public.badge_create_purchase_order(p_plan text, p_renewal_channel text DEFAULT 'card'::text)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
declare
  v_uid uuid := auth.uid();
  v_dob date;
  v_order uuid;
  v_price numeric(12,2);
  v_inventory_limit integer;
  v_count integer;
  v_app public.badge_identity_applications%rowtype;
  v_username text;
  v_plan_enabled boolean;
  v_active_entitlement text;
  v_active_expires_at timestamptz;
  v_existing public.badge_purchase_orders%rowtype;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if p_plan is null or p_renewal_channel is null
     or p_plan not in ('permanent','monthly')
     or p_renewal_channel not in ('card','mpesa_manual') then
    raise exception 'Invalid verification plan or payment channel';
  end if;
  if p_plan = 'permanent' and p_renewal_channel <> 'card' then
    raise exception 'Permanent verification is a one-time card payment';
  end if;

  perform pg_advisory_xact_lock(
    hashtextextended('banterlore_badge_purchase:' || v_uid::text, 0));
  select entitlement_type, expires_at
    into v_active_entitlement, v_active_expires_at
  from public.verification_badges
  where user_id = v_uid and status = 'active'
    and (expires_at is null or expires_at > now())
  for update;
  if found then
    return jsonb_build_object('success', false,
      'code', 'already_verified_active_badge',
      'error', 'You already have an active verification badge',
      'entitlement_type', v_active_entitlement,
      'expires_at', v_active_expires_at);
  end if;

  -- Idempotent double-tap / resume: reuse a live checkout.
  select * into v_existing from public.badge_purchase_orders
  where user_id = v_uid and plan = p_plan
    and renewal_channel = p_renewal_channel
    and status in ('pending','initialized') and reserved_until > now()
  order by created_at desc limit 1 for update;
  if found then
    return jsonb_build_object('success', true, 'existing', true,
      'order_id', v_existing.id, 'plan', v_existing.plan,
      'amount_kes', v_existing.amount_kes, 'currency', 'KES',
      'renewal_channel', v_existing.renewal_channel,
      'order_status', v_existing.status,
      'checkout_url', v_existing.checkout_url,
      'paystack_reference', v_existing.paystack_reference);
  end if;
  if exists (select 1 from public.badge_purchase_orders
             where user_id = v_uid and status = 'paid_pending_identity') then
    return jsonb_build_object('success', false, 'code', 'under_review',
      'error', 'Your payment is received and your verification is under review');
  end if;

  select date_of_birth into v_dob from public.profiles where user_id = v_uid;
  if v_dob is null or v_dob > (current_date - interval '18 years')::date then
    return jsonb_build_object('success', false, 'code', 'under_18_or_unknown',
      'error', 'Verification is available only to people aged 18 or older');
  end if;

  select * into v_app from public.badge_identity_applications
  where user_id = v_uid and requested_plan = p_plan
  order by submitted_at desc limit 1 for update;
  if not found or v_app.status not in ('awaiting_payment','pending','approved') then
    return jsonb_build_object('success', false, 'code', 'identity_required',
      'error', 'Submit your identity details and documents for the selected plan before purchasing');
  end if;

  select username into v_username from public.profiles where user_id = v_uid;
  if v_app.username_at_submission is not null then
    if lower(coalesce(v_username,'')) is distinct from v_app.username_at_submission then
      return jsonb_build_object('success', false, 'code', 'username_changed',
        'error', 'Your username changed after you submitted your ID. Submit your details again before payment');
    end if;
  elsif lower(coalesce(v_username,''))
        is distinct from public.badge_normalize_legal_username(v_app.legal_name) then
    return jsonb_build_object('success', false, 'code', 'username_mismatch',
      'error', 'Your username must match the submitted legal identity before payment');
  end if;

  if p_plan = 'permanent' and (
    exists (select 1 from public.badge_subscriptions
            where user_id = v_uid and status in ('pending','active','past_due'))
    or exists (select 1 from public.badge_purchase_orders
               where user_id = v_uid and plan = 'monthly'
                 and (status in ('paid_pending_identity','active')
                      or (status in ('pending','initialized')
                          and reserved_until > now())))
  ) then
    return jsonb_build_object('success', false,
      'error', 'Finish or cancel your monthly verification checkout before purchasing permanent verification');
  end if;
  if p_plan = 'monthly' and exists (
    select 1 from public.badge_purchase_orders
    where user_id = v_uid and plan = 'permanent'
      and (status in ('paid_pending_identity','active')
           or (status in ('pending','initialized') and reserved_until > now()))
  ) then
    return jsonb_build_object('success', false,
      'error', 'Finish or cancel your permanent verification checkout before purchasing monthly verification');
  end if;

  if p_plan = 'permanent' then
    select permanent_price_kes, permanent_inventory_limit, permanent_enabled
      into v_price, v_inventory_limit, v_plan_enabled
    from public.badge_pricing_settings where id = true;
    if not coalesce(v_plan_enabled,false) or v_price is null then
      return jsonb_build_object('success', false,
        'error', 'Permanent verification is currently unavailable');
    end if;
    perform pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    select count(*) into v_count from public.badge_purchase_orders
    where plan = 'permanent'
      and (status in ('paid_pending_identity','active')
           or (status in ('pending','initialized') and reserved_until > now()));
    if v_count >= coalesce(v_inventory_limit,1000) then
      return jsonb_build_object('success', false, 'code', 'sold_out',
        'error', 'All permanent verification badges have been sold or reserved');
    end if;
  else
    select monthly_price_kes, monthly_enabled into v_price, v_plan_enabled
    from public.badge_pricing_settings where id = true;
    if not coalesce(v_plan_enabled,false) or v_price is null then
      return jsonb_build_object('success', false,
        'error', 'Monthly verification is currently unavailable');
    end if;
    if exists (select 1 from public.badge_subscriptions
               where user_id = v_uid
                 and status in ('pending','active','past_due')) then
      return jsonb_build_object('success', false,
        'error', 'You already have an active or pending monthly subscription');
    end if;
  end if;

  insert into public.badge_purchase_orders
    (user_id, plan, amount_kes, currency, status, reserved_until,
     renewal_channel, identity_application_id)
  values (v_uid, p_plan, v_price, 'KES', 'pending',
          now() + interval '30 minutes', p_renewal_channel, v_app.id)
  returning id into v_order;

  return jsonb_build_object('success', true, 'existing', false,
    'order_id', v_order, 'plan', p_plan, 'amount_kes', v_price,
    'currency', 'KES', 'renewal_channel', p_renewal_channel,
    'order_status', 'pending', 'application_id', v_app.id);
end $function$;

CREATE OR REPLACE FUNCTION public.enforce_badge_order_identity_precondition()
 RETURNS trigger
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
declare
  v_app public.badge_identity_applications%rowtype;
  v_username text;
begin
  select * into v_app from public.badge_identity_applications
  where user_id = new.user_id and requested_plan = new.plan
  order by submitted_at desc limit 1 for update;
  if not found or v_app.status not in ('awaiting_payment','pending','approved') then
    raise exception 'Submit identity documents for the selected plan before payment';
  end if;
  select username into v_username from public.profiles where user_id = new.user_id;
  if v_app.username_at_submission is not null then
    if lower(coalesce(v_username,'')) is distinct from v_app.username_at_submission then
      raise exception 'Username changed after ID submission; submit details again before payment';
    end if;
  elsif lower(coalesce(v_username,''))
        is distinct from public.badge_normalize_legal_username(v_app.legal_name) then
    raise exception 'Username must still match the submitted legal identity before payment';
  end if;
  if new.identity_application_id is null then
    new.identity_application_id := v_app.id;
  end if;
  return new;
end $function$;

CREATE OR REPLACE FUNCTION public.enforce_badge_identity_plan_availability()
 RETURNS trigger
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE v_settings public.badge_pricing_settings%ROWTYPE;v_count integer;
BEGIN
  IF NEW.status NOT IN ('awaiting_payment','pending','under_review','approved') THEN RETURN NEW; END IF;
  SELECT * INTO v_settings FROM public.badge_pricing_settings WHERE id=true;
  IF NEW.requested_plan='permanent' THEN
    IF NOT COALESCE(v_settings.permanent_enabled,false) THEN
      RAISE EXCEPTION 'Permanent verification is currently unavailable';
    END IF;
    SELECT count(*) INTO v_count FROM public.badge_purchase_orders
    WHERE plan='permanent' AND (
      status IN ('paid_pending_identity','active') OR
      (status IN ('pending','initialized') AND reserved_until>now())
    );
    IF v_count>=COALESCE(v_settings.permanent_inventory_limit,1000) THEN
      RAISE EXCEPTION 'Permanent verification inventory is sold out or fully reserved';
    END IF;
  ELSIF NEW.requested_plan='monthly' THEN
    IF NOT COALESCE(v_settings.monthly_enabled,false) OR v_settings.monthly_price_kes IS NULL THEN
      RAISE EXCEPTION 'Monthly verification is currently unavailable';
    END IF;
  ELSE
    RAISE EXCEPTION 'Choose a valid verification plan';
  END IF;
  RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION public.prevent_disabling_badge_plan_with_open_identity_applications()
 RETURNS trigger
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
BEGIN
  IF OLD.permanent_enabled AND NOT NEW.permanent_enabled AND EXISTS(
    SELECT 1 FROM public.badge_identity_applications a
    WHERE a.requested_plan='permanent' AND a.status IN ('awaiting_payment','pending','under_review')
  ) THEN
    RAISE EXCEPTION 'Resolve pending permanent identity applications before disabling the plan; approved applications remain eligible to complete purchase';
  END IF;
  IF OLD.monthly_enabled AND NOT NEW.monthly_enabled AND EXISTS(
    SELECT 1 FROM public.badge_identity_applications a
    WHERE a.requested_plan='monthly' AND a.status IN ('awaiting_payment','pending','under_review')
  ) THEN
    RAISE EXCEPTION 'Resolve pending monthly identity applications before disabling the plan; approved applications remain eligible to complete purchase';
  END IF;
  RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION public.badge_apply_verified_payment(p_order_id uuid, p_paystack_reference text, p_paystack_transaction_id text, p_customer_code text DEFAULT NULL::text, p_authorization_code text DEFAULT NULL::text, p_subscription_code text DEFAULT NULL::text, p_payment_legal_name text DEFAULT NULL::text, p_renewal_channel text DEFAULT 'card'::text)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
declare
  v_order public.badge_purchase_orders%rowtype;
  v_count integer;
  v_limit integer;
  v_app public.badge_identity_applications%rowtype;
  v_period_start timestamptz := now();
  v_period_end timestamptz := now() + interval '1 month';
  v_clean_payment_name text :=
    lower(regexp_replace(trim(coalesce(p_payment_legal_name,'')),'[[:space:]]+','','g'));
  v_name_matches boolean;
  v_result jsonb;
begin
  if auth.role() <> 'service_role'
     and current_user not in ('postgres','supabase_admin') then
    raise exception 'Service role required' using errcode = '42501';
  end if;
  select * into v_order from public.badge_purchase_orders
  where id = p_order_id for update;
  if not found then
    return jsonb_build_object('success', false, 'error', 'Purchase order not found');
  end if;
  if v_order.status in ('paid_pending_identity','active','refund_pending','refund_failed') then
    if v_order.paystack_reference is not null
       and p_paystack_reference is distinct from v_order.paystack_reference then
      return jsonb_build_object('success', false, 'code', 'reference_mismatch',
        'error', 'A different payment reference was already applied to this order',
        'status', v_order.status);
    end if;
    return jsonb_build_object('success', true, 'status', v_order.status,
      'idempotent', true);
  end if;
  if v_order.status not in ('pending','initialized')
     or v_order.reserved_until < now() then
    return jsonb_build_object('success', false,
      'error', 'Purchase order is expired or not payable');
  end if;
  if nullif(p_paystack_reference,'') is null or p_paystack_transaction_id is null then
    return jsonb_build_object('success', false,
      'error', 'Verified Paystack transaction identifiers are required');
  end if;
  if p_renewal_channel is distinct from v_order.renewal_channel then
    return jsonb_build_object('success', false,
      'error', 'Payment channel does not match the order');
  end if;

  if v_order.plan = 'permanent' then
    perform pg_advisory_xact_lock(hashtext('banterlore_permanent_badge_inventory'));
    select permanent_inventory_limit into v_limit
    from public.badge_pricing_settings where id = true;
    select count(*) into v_count from public.badge_purchase_orders
    where plan = 'permanent'
      and status in ('paid_pending_identity','active','refund_pending','refund_failed');
    if v_count >= coalesce(v_limit,1000) then
      update public.badge_purchase_orders
      set status = 'refunded', updated_at = now() where id = p_order_id;
      return jsonb_build_object('success', false, 'code', 'sold_out',
        'error', 'Permanent badge inventory is exhausted; payment requires refund');
    end if;
  end if;

  update public.badge_purchase_orders set
    status = 'paid_pending_identity',
    paystack_reference = p_paystack_reference,
    paystack_transaction_id = p_paystack_transaction_id,
    paystack_customer_code = p_customer_code,
    paystack_authorization_code = p_authorization_code,
    paystack_subscription_code = p_subscription_code,
    payment_legal_name = coalesce(
      nullif(trim(coalesce(p_payment_legal_name,'')),''), payment_legal_name),
    paid_at = now(), updated_at = now()
  where id = p_order_id returning * into v_order;

  select * into v_app from public.badge_identity_applications
  where id = v_order.identity_application_id
     or (v_order.identity_application_id is null
         and user_id = v_order.user_id and requested_plan = v_order.plan)
  order by submitted_at desc limit 1 for update;

  if found and nullif(trim(coalesce(p_payment_legal_name,'')),'') is not null then
    v_name_matches :=
      v_app.legal_name is not null
      and lower(regexp_replace(trim(v_app.legal_name),'[[:space:]]+','','g'))
          = v_clean_payment_name;
    update public.badge_identity_applications set
      payment_name = trim(p_payment_legal_name),
      payment_name_match = coalesce(v_name_matches, false),
      updated_at = now()
    where id = v_app.id returning * into v_app;
  end if;

  if v_order.plan = 'monthly' then
    select coalesce(current_period_end, now()) into v_period_start
    from public.badge_subscriptions
    where user_id = v_order.user_id
      and status in ('active','expired','cancelled','past_due')
    order by created_at desc limit 1 for update;
    v_period_start := greatest(coalesce(v_period_start, now()), now());
    v_period_end := v_period_start + interval '1 month';
    update public.badge_subscriptions set
      order_id = p_order_id,
      paystack_subscription_code =
        coalesce(p_subscription_code, paystack_subscription_code),
      paystack_customer_code = coalesce(p_customer_code, paystack_customer_code),
      status = 'pending', renewal_channel = v_order.renewal_channel,
      current_period_start = v_period_start,
      current_period_end = v_period_end, updated_at = now()
    where user_id = v_order.user_id
      and status in ('active','expired','cancelled','past_due');
    if not found then
      insert into public.badge_subscriptions
        (user_id, order_id, paystack_subscription_code, paystack_customer_code,
         status, renewal_channel, current_period_start, current_period_end)
      values (v_order.user_id, p_order_id, p_subscription_code, p_customer_code,
              'pending', v_order.renewal_channel, v_period_start, v_period_end);
    end if;
  end if;

  if v_app.id is not null and v_app.status = 'approved' then
    if v_clean_payment_name = ''
       or coalesce(v_app.payment_name_match,false)
       or coalesce(v_app.payment_identity_verified_by_admin,false) then
      v_result := public.bl_activate_paid_badge(p_order_id, v_order.user_id);
      return v_result || jsonb_build_object('identity_status','approved');
    end if;
    -- Approved ID but a different payer name: back under review.
    update public.badge_identity_applications
    set status = 'under_review', updated_at = now() where id = v_app.id;
    perform public.bl_notify_user(v_order.user_id, 'badge_under_review',
      'Verification under review',
      'Your payment was received. Your verification is under review.',
      '/dashboard', 'badge_under_review:' || p_order_id::text);
    return jsonb_build_object('success', true,
      'status', 'paid_pending_identity', 'identity_status', 'under_review',
      'payment_name_match', false);
  end if;

  -- Payment succeeded: only now does the application enter review.
  if v_app.id is not null then
    update public.badge_identity_applications
    set status = 'under_review', updated_at = now()
    where id = v_app.id
      and status in ('awaiting_payment','pending','resubmission_required',
                     'under_review');
    v_app.status := 'under_review';
  end if;
  perform public.bl_notify_user(v_order.user_id, 'badge_under_review',
    'Verification under review',
    'Your payment was received. Your verification is under review.',
    '/dashboard', 'badge_under_review:' || p_order_id::text);
  return jsonb_build_object('success', true,
    'status', 'paid_pending_identity',
    'identity_status', coalesce(v_app.status,'not_submitted'),
    'payment_name_match', coalesce(v_app.payment_name_match,false));
end $function$;

CREATE OR REPLACE FUNCTION public.badge_admin_review_identity(p_application_id uuid, p_decision text, p_notes text DEFAULT NULL::text)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
declare
  v_app public.badge_identity_applications%rowtype;
  v_order public.badge_purchase_orders%rowtype;
  v_decision text := case lower(coalesce(p_decision,''))
    when 'approve' then 'approved' when 'approved' then 'approved'
    when 'reject' then 'rejected' when 'rejected' then 'rejected'
    when 'request_id' then 'resubmission_required'
    when 'resubmission_required' then 'resubmission_required'
    else null end;
  v_activated boolean := false;
  v_payment_required boolean := false;
  v_result jsonb;
begin
  perform public.bl_require_super_admin();
  if v_decision is null then
    raise exception 'Invalid identity review decision';
  end if;

  select * into v_app from public.badge_identity_applications
  where id = p_application_id for update;
  if not found then raise exception 'Identity application not found'; end if;

  if v_app.status = 'approved' and v_decision = 'approved' then
    -- Idempotent re-approve; also completes activation for legacy
    -- rows stranded by the old payment-name gate.
    select * into v_order from public.badge_purchase_orders
    where user_id = v_app.user_id and plan = v_app.requested_plan
      and status = 'paid_pending_identity'
    order by paid_at desc nulls last, created_at desc limit 1 for update;
    if found then
      v_result := public.bl_activate_paid_badge(v_order.id, auth.uid());
      v_activated := coalesce((v_result->>'success')::boolean,false);
    end if;
    return jsonb_build_object('success', true, 'idempotent', true,
      'application_id', p_application_id, 'status', 'approved',
      'badge_activated', v_activated, 'order_id', v_order.id);
  end if;
  if v_app.status <> 'under_review' then
    raise exception 'Only paid identity applications under review can be reviewed';
  end if;

  if v_decision = 'approved' then
    if v_app.requested_plan not in ('permanent','monthly') then
      raise exception 'Application has no valid requested plan';
    end if;
    if v_app.username_at_submission is not null and not exists (
      select 1 from public.profiles
      where user_id = v_app.user_id
        and lower(username) = v_app.username_at_submission) then
      raise exception 'The profile username changed after ID submission; request a new ID upload instead of approving';
    end if;
  elsif v_decision = 'rejected' then
    if exists (select 1 from public.badge_purchase_orders
               where user_id = v_app.user_id and plan = v_app.requested_plan
                 and status = 'paid_pending_identity') then
      raise exception 'A paid verification order must be refunded through the admin rejection-and-refund action before rejecting identity';
    end if;
    if exists (select 1 from public.badge_purchase_orders
               where user_id = v_app.user_id and plan = v_app.requested_plan
                 and status = 'refund_failed') then
      raise exception 'The badge payment refund failed. Resolve the refund before rejecting this identity application';
    end if;
    if exists (select 1 from public.badge_purchase_orders
               where user_id = v_app.user_id and plan = v_app.requested_plan
                 and status = 'active') then
      raise exception 'An active verification badge cannot be rejected through identity review';
    end if;
  end if;

  update public.badge_identity_applications set
    status = v_decision, reviewer_id = auth.uid(),
    reviewer_notes = nullif(trim(coalesce(p_notes,'')),''),
    reviewed_at = now(), updated_at = now(),
    payment_identity_verified_by_admin =
      case when v_decision = 'approved' then true
           else payment_identity_verified_by_admin end
  where id = p_application_id returning * into v_app;

  if v_decision = 'approved' then
    perform set_config('app.bypass_profile_guard','on',true);
    update public.profiles
    set verified_legal_name = coalesce(v_app.legal_name, verified_legal_name)
    where user_id = v_app.user_id;
    select * into v_order from public.badge_purchase_orders
    where user_id = v_app.user_id and plan = v_app.requested_plan
      and status = 'paid_pending_identity'
    order by paid_at desc nulls last, created_at desc limit 1 for update;
    if found then
      v_result := public.bl_activate_paid_badge(v_order.id, auth.uid());
      if not coalesce((v_result->>'success')::boolean,false) then
        raise exception 'Badge activation failed: %', v_result->>'error';
      end if;
      v_activated := true;
    else
      v_payment_required := true;
      perform public.bl_notify_user(v_app.user_id, 'badge_approved',
        'Identity approved',
        'Your identity was approved. Complete payment to activate your verification badge.',
        '/dashboard', 'badge_identity_approved:' || p_application_id::text);
    end if;
  elsif v_decision = 'resubmission_required' then
    perform public.bl_notify_user(v_app.user_id, 'badge_id_requested',
      'New ID upload needed',
      coalesce(nullif(trim(coalesce(p_notes,'')),''),
        'Please upload a clearer identity document to continue verification.'),
      '/dashboard',
      'badge_id_requested:' || p_application_id::text || ':'
        || extract(epoch from v_app.submitted_at)::bigint::text);
  else
    perform public.bl_notify_user(v_app.user_id, 'badge_rejected',
      'Verification not approved',
      coalesce(nullif(trim(coalesce(p_notes,'')),''),
        'Your verification application was not approved.'),
      '/dashboard', 'badge_rejected:' || p_application_id::text);
  end if;

  insert into public.badge_admin_audit
    (actor_user_id, target_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), v_app.user_id, 'identity_' || v_decision,
    'badge_identity_application', p_application_id,
    jsonb_build_object('notes', p_notes,
      'requested_plan', v_app.requested_plan,
      'payment_required_after_approval', v_payment_required,
      'badge_activated', v_activated, 'order_id', v_order.id));

  return jsonb_build_object('success', true,
    'application_id', p_application_id, 'status', v_decision,
    'badge_activated', v_activated, 'payment_required', v_payment_required,
    'payment_identity_review_required', false, 'order_id', v_order.id);
end $function$;

CREATE OR REPLACE FUNCTION public.badge_admin_list_purchase_reviews(p_status text DEFAULT NULL::text, p_limit integer DEFAULT 50, p_offset integer DEFAULT 0)
 RETURNS jsonb
 LANGUAGE plpgsql
 STABLE SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
declare v_rows jsonb; v_total integer;
begin
  perform public.bl_require_super_admin();
  -- Admin queue is paid applications only: unpaid awaiting_payment
  -- rows are never listed, whatever filter the caller sends.
  select count(*) into v_total from public.badge_identity_applications a
  where a.status <> 'awaiting_payment'
    and a.status = case when p_status is null or p_status = 'pending'
                        then 'under_review' else p_status end;
  select coalesce(jsonb_agg(to_jsonb(r) order by r.submitted_at desc),'[]'::jsonb)
  into v_rows from (
    select a.id as application_id, a.user_id, a.status, a.requested_plan,
      a.display_name_at_submission, a.username_at_submission,
      p.display_name as profile_display_name, p.username as profile_username,
      a.legal_name, a.date_of_birth, a.id_document_type, a.id_document_key,
      a.payment_name, a.payment_name_match,
      a.payment_identity_verified_by_admin,
      a.reviewer_notes, a.submitted_at, a.reviewed_at,
      o.id as order_id, o.status as order_status, o.plan as order_plan,
      o.amount_kes, o.currency, o.renewal_channel, o.paid_at,
      o.payment_legal_name, o.created_at as order_created_at,
      public.bl_badge_handle_review_flags(a.requested_plan,
        a.username_at_submission, p.username,
        a.display_name_at_submission, p.display_name,
        a.legal_name, a.payment_name, a.payment_name_match) as handle_review
    from public.badge_identity_applications a
    left join public.profiles p on p.user_id = a.user_id
    left join lateral (
      select * from public.badge_purchase_orders
      where identity_application_id = a.id
         or (identity_application_id is null and user_id = a.user_id
             and plan = a.requested_plan)
      order by created_at desc limit 1
    ) o on true
    where a.status <> 'awaiting_payment'
      and a.status = case when p_status is null or p_status = 'pending'
                          then 'under_review' else p_status end
    order by a.submitted_at desc
    limit least(greatest(coalesce(p_limit,50),1),200)
    offset greatest(coalesce(p_offset,0),0)
  ) r;
  return jsonb_build_object('success', true, 'total', v_total,
    'limit', least(greatest(coalesce(p_limit,50),1),200),
    'offset', greatest(coalesce(p_offset,0),0), 'rows', v_rows);
end $function$;

CREATE OR REPLACE FUNCTION public.badge_admin_get_sales_overview()
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE
  v_uid uuid:=auth.uid();
  v_limit integer;
  v_sold integer;
  v_reserved integer;
BEGIN
  PERFORM public.bl_require_super_admin();
  SELECT permanent_inventory_limit INTO v_limit FROM public.badge_pricing_settings WHERE id=true;
  SELECT count(*) FILTER (WHERE status IN ('paid_pending_identity','active')),
         count(*) FILTER (WHERE status IN ('pending','initialized') AND reserved_until>now())
  INTO v_sold,v_reserved FROM public.badge_purchase_orders WHERE plan='permanent';

  RETURN jsonb_build_object(
    'pricing',COALESCE((SELECT to_jsonb(x) FROM (
      SELECT permanent_price_kes,permanent_enabled,permanent_inventory_limit,
        monthly_price_kes,monthly_enabled FROM public.badge_pricing_settings WHERE id=true
    ) x),'{}'::jsonb),
    'applications',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.submitted_at ASC) FROM (
      SELECT a.id,a.user_id,p.username,p.display_name,a.legal_name,a.date_of_birth,
        a.handle_at_submission,a.requested_plan,a.payment_name,a.payment_name_match,
        a.payment_identity_verified_by_admin,a.id_document_type,a.id_document_key,
        a.status,a.submitted_at,a.reviewer_notes,
        a.display_name_at_submission,a.username_at_submission,
        public.bl_badge_handle_review_flags(a.requested_plan,
          a.username_at_submission,p.username,
          a.display_name_at_submission,p.display_name,
          a.legal_name,a.payment_name,a.payment_name_match) AS handle_review
      FROM public.badge_identity_applications a LEFT JOIN public.profiles p ON p.user_id=a.user_id
      WHERE a.status IN ('under_review','resubmission_required')
      ORDER BY a.submitted_at ASC LIMIT 200
    ) x),'[]'::jsonb),
    'payment_identity_reviews',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.paid_at ASC) FROM (
      SELECT a.id AS application_id,o.id AS order_id,o.user_id,p.username,p.display_name,
        a.legal_name,a.payment_name,a.payment_name_match,a.id_document_type,a.id_document_key,
        o.plan,o.amount_kes,o.paid_at,
        a.display_name_at_submission,a.username_at_submission,a.requested_plan,
        public.bl_badge_handle_review_flags(a.requested_plan,
          a.username_at_submission,p.username,
          a.display_name_at_submission,p.display_name,
          a.legal_name,a.payment_name,a.payment_name_match) AS handle_review
      FROM public.badge_identity_applications a
      JOIN public.badge_purchase_orders o ON o.user_id=a.user_id
        AND o.plan=a.requested_plan AND o.status='paid_pending_identity'
      LEFT JOIN public.profiles p ON p.user_id=o.user_id
      WHERE a.status='approved' AND a.payment_identity_verified_by_admin=false
      ORDER BY o.paid_at ASC LIMIT 100
    ) x),'[]'::jsonb),
    'orders',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.created_at DESC) FROM (
      SELECT o.id,o.user_id,p.username,o.plan,o.amount_kes,o.currency,o.status,
        o.renewal_channel,o.paystack_reference,o.paystack_transaction_id,o.created_at,o.paid_at
      FROM public.badge_purchase_orders o LEFT JOIN public.profiles p ON p.user_id=o.user_id
      ORDER BY o.created_at DESC LIMIT 100
    ) x),'[]'::jsonb),
    'subscriptions',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.created_at DESC) FROM (
      SELECT s.id,s.user_id,p.username,s.order_id,s.status,s.renewal_channel,
        s.current_period_start,s.current_period_end,s.cancel_at_period_end,
        s.last_charge_at,s.next_payment_at,s.created_at
      FROM public.badge_subscriptions s LEFT JOIN public.profiles p ON p.user_id=s.user_id
      ORDER BY s.created_at DESC LIMIT 100
    ) x),'[]'::jsonb),
    'payments',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.paid_at DESC NULLS LAST) FROM (
      SELECT b.id,b.user_id,p.username,b.order_id,b.amount_kes,b.currency,
        b.status,b.paid_at,b.paystack_reference,b.created_at
      FROM public.badge_subscription_payments b LEFT JOIN public.profiles p ON p.user_id=b.user_id
      ORDER BY b.paid_at DESC NULLS LAST LIMIT 100
    ) x),'[]'::jsonb),
    'refunds',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.updated_at DESC) FROM (
      SELECT r.id,r.order_id,r.user_id,p.username,r.paystack_transaction_id,
        r.paystack_reference,r.amount_kes,r.currency,r.reason,r.status,
        r.paystack_refund_reference,r.updated_at
      FROM public.badge_refund_records r LEFT JOIN public.profiles p ON p.user_id=r.user_id
      ORDER BY r.updated_at DESC LIMIT 100
    ) x),'[]'::jsonb),
    'onboarding',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.submitted_at ASC NULLS LAST) FROM (
      SELECT r.id,r.user_id,p.username,p.display_name,r.status,r.starts_at,r.ends_at,
        r.original_content_declared,r.watermark_free_declared,r.ai_generated_content_declared,
        r.ai_content_details,r.submitted_at,r.reviewer_notes,r.monetization_eligible_at
      FROM public.creator_onboarding_reviews r LEFT JOIN public.profiles p ON p.user_id=r.user_id
      WHERE r.status IN ('submitted','under_review','completed','rejected')
      ORDER BY r.submitted_at ASC NULLS LAST LIMIT 200
    ) x),'[]'::jsonb),
    'monetization',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.submitted_at ASC) FROM (
      SELECT m.id,m.user_id,p.username,p.display_name,m.pathway,m.status,
        m.eligibility_snapshot,m.applicant_notes,m.reviewer_notes,m.submitted_at
      FROM public.creator_monetization_applications m LEFT JOIN public.profiles p ON p.user_id=m.user_id
      WHERE m.status IN ('pending','under_review')
      ORDER BY m.submitted_at ASC LIMIT 200
    ) x),'[]'::jsonb),
    'holders',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.granted_at DESC NULLS LAST) FROM (
      SELECT b.id,b.user_id,p.username,p.display_name,p.avatar_url,
        CASE WHEN b.purchase_order_id IS NOT NULL THEN 'purchased'
             WHEN b.granted_by IS NOT NULL THEN 'admin_granted'
             ELSE 'legacy_unknown' END AS source,
        COALESCE(b.entitlement_type,'legacy') AS entitlement_type,
        b.granted_at,b.expires_at,
        (b.expires_at IS NULL OR b.expires_at>now()) AS is_active,
        b.purchase_order_id,b.notes
      FROM public.verification_badges b
      LEFT JOIN public.profiles p ON p.user_id=b.user_id
      ORDER BY b.granted_at DESC NULLS LAST LIMIT 1000
    ) x),'[]'::jsonb),
    'buyers',COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.paid_at DESC NULLS LAST) FROM (
      SELECT o.id AS order_id,o.user_id,p.username,p.display_name,p.avatar_url,
        o.plan,o.amount_kes,o.currency,o.status,o.paid_at,o.created_at,
        (b.id IS NOT NULL) AS badge_active,
        b.entitlement_type,b.expires_at
      FROM public.badge_purchase_orders o
      LEFT JOIN public.profiles p ON p.user_id=o.user_id
      LEFT JOIN public.verification_badges b
        ON b.purchase_order_id=o.id AND (b.expires_at IS NULL OR b.expires_at>now())
      WHERE o.status IN ('paid_pending_identity','active')
      ORDER BY o.paid_at DESC NULLS LAST LIMIT 500
    ) x),'[]'::jsonb),
    'summary',jsonb_build_object(
      'orders_total',(SELECT count(*) FROM public.badge_purchase_orders),
      'orders_paid',(SELECT count(*) FROM public.badge_purchase_orders WHERE status IN ('paid_pending_identity','active')),
      'subscriptions_active',(SELECT count(*) FROM public.badge_subscriptions WHERE status='active'),
      'payments_total',(SELECT count(*) FROM public.badge_subscription_payments),
      'refunds_pending',(SELECT count(*) FROM public.badge_refund_records WHERE status='pending'),
      'refunds_failed',(SELECT count(*) FROM public.badge_refund_records WHERE status='failed'),
      'permanent_sold',COALESCE(v_sold,0),
      'permanent_reserved',COALESCE(v_reserved,0),
      'permanent_remaining',GREATEST(0,COALESCE(v_limit,1000)-COALESCE(v_sold,0)-COALESCE(v_reserved,0)),
      'pending_identity_reviews',(SELECT count(*) FROM public.badge_identity_applications WHERE status IN ('under_review','resubmission_required')),
      'pending_payment_identity_reviews',(SELECT count(*) FROM public.badge_purchase_orders WHERE status='paid_pending_identity'),
      'pending_monetization_reviews',(SELECT count(*) FROM public.creator_monetization_applications WHERE status IN ('pending','under_review')),
      'holders_total',(SELECT count(*) FROM public.verification_badges),
      'holders_active',(SELECT count(*) FROM public.verification_badges WHERE expires_at IS NULL OR expires_at>now()),
      'holders_purchased',(SELECT count(*) FROM public.verification_badges WHERE purchase_order_id IS NOT NULL),
      'holders_admin_granted',(SELECT count(*) FROM public.verification_badges WHERE purchase_order_id IS NULL AND granted_by IS NOT NULL),
      'holders_legacy_unknown',(SELECT count(*) FROM public.verification_badges WHERE purchase_order_id IS NULL AND granted_by IS NULL),
      'holders_monthly',(SELECT count(*) FROM public.verification_badges WHERE entitlement_type='monthly'),
      'holders_permanent',(SELECT count(*) FROM public.verification_badges WHERE entitlement_type='permanent'),
      'holders_legacy',(SELECT count(*) FROM public.verification_badges WHERE COALESCE(entitlement_type,'legacy')='legacy')
    )
  );
END;
$function$;

CREATE OR REPLACE FUNCTION public.get_my_verification_badge_status()
 RETURNS jsonb
 LANGUAGE plpgsql
 STABLE SECURITY DEFINER
 SET search_path TO ''
AS $function$
declare
  v_uid uuid := auth.uid();
  v_badge public.verification_badges%rowtype;
  v_found boolean;
  v_active boolean := false;
  v_status text := 'none';
  v_source text;
  v_tier text;
  v_profile_verified boolean := false;
  v_sub jsonb;
  v_renewal_mode text := 'none';
  v_app public.badge_identity_applications%rowtype;
  v_order public.badge_purchase_orders%rowtype;
  v_dashboard text;
  v_next text;
  v_wait_days integer := 30;
  v_ent public.creator_monetization_entitlements%rowtype;
  v_ent_found boolean := false;
  v_eligible_at timestamptz;
  v_monetization jsonb;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;

  select * into v_badge from public.verification_badges where user_id = v_uid;
  v_found := found;
  select coalesce(is_verified,false) into v_profile_verified
  from public.profiles where user_id = v_uid;
  v_profile_verified := coalesce(v_profile_verified,false);
  select jsonb_build_object('status', s.status,
           'current_period_end', s.current_period_end,
           'cancel_at_period_end', s.cancel_at_period_end,
           'renewal_channel', s.renewal_channel)
    into v_sub
  from public.badge_subscriptions s where s.user_id = v_uid
  order by s.created_at desc nulls last limit 1;

  select * into v_app from public.badge_identity_applications
  where user_id = v_uid order by submitted_at desc limit 1;
  select * into v_order from public.badge_purchase_orders
  where user_id = v_uid
    and status in ('pending','initialized','paid_pending_identity',
                   'refund_pending','refund_failed')
    and (status not in ('pending','initialized') or reserved_until > now())
  order by created_at desc limit 1;

  if v_found then
    v_active := v_badge.status = 'active'
                and (v_badge.expires_at is null or v_badge.expires_at > now());
    v_status := case when v_active then 'active'
                     when v_badge.status = 'active' then 'expired'
                     else v_badge.status end;
    v_source := case
      when v_badge.purchase_order_id is not null then 'purchased'
      when v_badge.status = 'revoked'
           and v_badge.last_purchase_order_id is not null
           and v_badge.granted_by = v_uid then 'purchased'
      when v_badge.entitlement_type = 'admin'
           or (v_badge.granted_by is not null and v_badge.granted_by <> v_uid)
        then 'manual'
      else 'legacy' end;
    v_tier := case when v_badge.entitlement_type = 'monthly'
                   then 'monthly' else 'permanent' end;
    if v_active and v_tier = 'monthly' then
      v_renewal_mode := case
        when v_sub is not null and v_sub->>'status' in ('active','past_due')
             and coalesce(v_sub->>'renewal_channel','card') = 'card'
             and not coalesce((v_sub->>'cancel_at_period_end')::boolean,false)
          then 'automatic_subscription' else 'manual_after_expiry' end;
    end if;
  end if;

  if v_active then
    v_dashboard := 'active'; v_next := 'none';
  elsif v_app.status = 'resubmission_required' then
    v_dashboard := 'action_required'; v_next := 'upload_id_again';
  elsif v_order.status = 'paid_pending_identity' then
    v_dashboard := 'under_review'; v_next := 'wait_for_review';
  elsif v_order.status in ('refund_pending','refund_failed') then
    v_dashboard := 'action_required'; v_next := 'contact_support';
  elsif v_app.status = 'rejected' then
    v_dashboard := 'action_required'; v_next := 'submit_details';
  elsif v_order.id is not null then
    v_dashboard := 'awaiting_payment'; v_next := 'complete_payment';
  elsif v_app.status in ('awaiting_payment','pending','under_review','approved') then
    v_dashboard := 'awaiting_payment'; v_next := 'pay';
  elsif v_found and v_status in ('expired','revoked') then
    v_dashboard := v_status; v_next := 'submit_details';
  else
    v_dashboard := 'none'; v_next := 'submit_details';
  end if;

  -- Permanent-badge monetization countdown. Only an active permanent
  -- badge takes this pathway; monthly and legacy badges stay on the
  -- standard criteria. Eligible date is the entitlement unlock time
  -- when one exists, otherwise badge grant + the admin wait days.
  select coalesce(permanent_wait_days,30) into v_wait_days
  from public.bl_monetization_criteria limit 1;
  v_wait_days := coalesce(v_wait_days,30);
  select * into v_ent from public.creator_monetization_entitlements
  where user_id = v_uid;
  v_ent_found := found;
  if v_active and v_badge.entitlement_type = 'permanent' then
    v_eligible_at := coalesce(
      case when v_ent_found and v_ent.status <> 'revoked'
           then v_ent.unlocks_at end,
      v_badge.granted_at + make_interval(days => v_wait_days));
  end if;
  v_monetization := jsonb_build_object(
    'pathway', case
      when v_active and v_badge.entitlement_type = 'permanent'
        then 'permanent_verification'
      when v_active and v_badge.entitlement_type = 'monthly'
        then 'monthly_badge_standard_criteria'
      when v_active then 'legacy_badge_standard_criteria'
      else 'standard_criteria' end,
    'wait_days', v_wait_days,
    'badge_granted_at', case when v_found then v_badge.granted_at end,
    'starts_at', case when v_ent_found then v_ent.starts_at
                      when v_active and v_badge.entitlement_type='permanent'
                      then v_badge.granted_at end,
    'eligible_at', v_eligible_at,
    'days_elapsed', case when v_eligible_at is null then null else
      greatest(0, least(v_wait_days,
        floor(extract(epoch from (now() - (v_eligible_at - make_interval(days => v_wait_days))))/86400)::integer)) end,
    'days_remaining', case when v_eligible_at is null then null else
      greatest(0, ceil(extract(epoch from (v_eligible_at - now()))/86400)::integer) end,
    'progress_percent', case when v_eligible_at is null or v_wait_days <= 0 then null else
      greatest(0, least(100, round(100.0 *
        extract(epoch from (now() - (v_eligible_at - make_interval(days => v_wait_days))))
        / (v_wait_days*86400))::integer)) end,
    'countdown_complete', v_eligible_at is not null and now() >= v_eligible_at,
    'eligible_now', public.creator_is_monetized(v_uid),
    'entitlement_status', case when v_ent_found then v_ent.status end,
    'standard_criteria', (select jsonb_build_object(
        'min_organic_views_90d', min_organic_views_90d,
        'min_lifetime_followers', min_lifetime_followers,
        'min_subscribers_90d', min_subscribers_90d,
        'permanent_wait_days', permanent_wait_days)
      from public.bl_monetization_criteria limit 1)
  );

  return jsonb_build_object(
    'success', true, 'user_id', v_uid, 'active', v_active,
    'status', v_status, 'source', v_source, 'tier', v_tier,
    'entitlement_type', case when v_found then v_badge.entitlement_type end,
    'badge_type', case when v_found then v_badge.badge_type end,
    'granted_at', case when v_found then v_badge.granted_at end,
    'expires_at', case when v_found then v_badge.expires_at end,
    'is_verified', v_active, 'profile_is_verified', v_profile_verified,
    'can_purchase', v_dashboard in ('none','expired','revoked')
                    or (v_dashboard = 'awaiting_payment' and v_order.id is null)
                    or (v_dashboard = 'action_required'
                        and v_app.status in ('rejected','resubmission_required')),
    'can_pay', v_dashboard = 'awaiting_payment',
    'can_renew', false, 'renewal_mode', v_renewal_mode,
    'renewal_eligible_at',
      case when v_active and v_tier = 'monthly' then v_badge.expires_at end,
    'purchase_block_code', case
      when v_active then 'already_verified_active_badge'
      when v_dashboard = 'under_review' then 'under_review' end,
    'purchase_block_reason', case
      when v_active then 'You already have an active verification badge'
      when v_dashboard = 'under_review'
        then 'Your payment was received and your verification is under review' end,
    'subscription', v_sub,
    'monetization', v_monetization,
    'handle_lock', jsonb_build_object(
      'permanent_handle_never_changes', true,
      'account_transfer_exception', true,
      'warning', 'Your username/handle should match the name on your ID. '
        || 'With a permanent badge your handle never changes — the only '
        || 'exception is an approved account transfer with a new ID review. '
        || 'Check your username in Settings before you buy or upload your ID.'),
    'dashboard_state', v_dashboard, 'next_action', v_next,
    'application', case when v_app.id is null then null else jsonb_build_object(
      'application_id', v_app.id, 'status', v_app.status,
      'requested_plan', v_app.requested_plan,
      'display_name', v_app.display_name_at_submission,
      'username', v_app.username_at_submission,
      'reviewer_notes', v_app.reviewer_notes,
      'submitted_at', v_app.submitted_at, 'reviewed_at', v_app.reviewed_at)
      end,
    'order', case when v_order.id is null then null else jsonb_build_object(
      'order_id', v_order.id, 'status', v_order.status,
      'plan', v_order.plan, 'amount_kes', v_order.amount_kes,
      'currency', v_order.currency, 'renewal_channel', v_order.renewal_channel,
      'checkout_url', v_order.checkout_url, 'paid_at', v_order.paid_at,
      'reserved_until', v_order.reserved_until) end
  );
end $function$;
