BEGIN;

CREATE TABLE IF NOT EXISTS public.creator_payout_status_events (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  withdrawal_id uuid NOT NULL REFERENCES public.withdrawal_requests(id),
  provider_event_id text NOT NULL UNIQUE,
  previous_status text,
  new_status text NOT NULL CHECK (new_status IN ('processing','completed','failed','reversed','cancelled')),
  provider_reference text NOT NULL,
  event_payload jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE public.creator_payout_status_events ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS creator_payout_status_events_owner_read ON public.creator_payout_status_events;
CREATE POLICY creator_payout_status_events_owner_read ON public.creator_payout_status_events
FOR SELECT TO authenticated USING (
  EXISTS(SELECT 1 FROM public.withdrawal_requests w
    WHERE w.id=withdrawal_id AND w.user_id=(select auth.uid()))
);
REVOKE INSERT,UPDATE,DELETE ON public.creator_payout_status_events FROM anon,authenticated;
GRANT SELECT ON public.creator_payout_status_events TO authenticated;

CREATE OR REPLACE FUNCTION public.bl_apply_payout_provider_status(
  p_withdrawal_id uuid,p_provider_event_id text,p_provider_reference text,
  p_new_status text,p_event_payload jsonb DEFAULT '{}'::jsonb
)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_row public.withdrawal_requests%ROWTYPE; v_previous text;
BEGIN
  IF COALESCE(auth.role(),'')<>'service_role' AND current_user NOT IN ('postgres','supabase_admin') THEN
    RAISE EXCEPTION 'Trusted payout provider webhook required' USING ERRCODE='42501';
  END IF;
  IF NULLIF(trim(p_provider_event_id),'') IS NULL OR NULLIF(trim(p_provider_reference),'') IS NULL
     OR p_new_status NOT IN ('processing','completed','failed','reversed','cancelled') THEN
    RAISE EXCEPTION 'Invalid payout provider event' USING ERRCODE='22023';
  END IF;
  IF EXISTS(SELECT 1 FROM public.creator_payout_status_events WHERE provider_event_id=p_provider_event_id) THEN
    RETURN jsonb_build_object('success',true,'duplicate',true);
  END IF;
  SELECT * INTO v_row FROM public.withdrawal_requests WHERE id=p_withdrawal_id FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'Withdrawal request not found' USING ERRCODE='P0002'; END IF;
  v_previous:=v_row.status;
  IF v_previous IN ('completed','reversed','cancelled') THEN
    RAISE EXCEPTION 'Terminal payout status cannot be changed' USING ERRCODE='22023';
  END IF;
  IF p_new_status='completed' AND v_previous<>'processing' THEN
    RAISE EXCEPTION 'Provider must acknowledge processing before completion' USING ERRCODE='22023';
  END IF;
  IF p_new_status='reversed' AND v_previous<>'completed' THEN
    RAISE EXCEPTION 'Only a completed provider payout can be reversed' USING ERRCODE='22023';
  END IF;
  UPDATE public.withdrawal_requests SET status=p_new_status,provider_reference=p_provider_reference,
    failure_reason=CASE WHEN p_new_status='failed' THEN p_event_payload->>'failure_reason' ELSE NULL END,
    completed_at=CASE WHEN p_new_status='completed' THEN now() ELSE completed_at END,updated_at=now()
  WHERE id=p_withdrawal_id;
  INSERT INTO public.creator_payout_status_events(withdrawal_id,provider_event_id,previous_status,new_status,
    provider_reference,event_payload)
  VALUES(p_withdrawal_id,p_provider_event_id,v_previous,p_new_status,p_provider_reference,COALESCE(p_event_payload,'{}'::jsonb));
  RETURN jsonb_build_object('success',true,'withdrawal_id',p_withdrawal_id,'status',p_new_status);
END;
$$;
REVOKE ALL ON FUNCTION public.bl_apply_payout_provider_status(uuid,text,text,text,jsonb) FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.bl_apply_payout_provider_status(uuid,text,text,text,jsonb) TO service_role;

COMMIT;
