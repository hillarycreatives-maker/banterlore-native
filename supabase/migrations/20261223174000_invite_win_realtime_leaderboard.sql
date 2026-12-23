BEGIN;
CREATE TABLE IF NOT EXISTS public.invite_win_leaderboard_events(
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  campaign_id uuid NOT NULL REFERENCES public.invite_win_campaigns(id) ON DELETE CASCADE,
  inviter_user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  referral_count integer NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE public.invite_win_leaderboard_events ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS invite_win_leaderboard_events_public_read ON public.invite_win_leaderboard_events;
CREATE POLICY invite_win_leaderboard_events_public_read ON public.invite_win_leaderboard_events
FOR SELECT TO anon,authenticated USING(true);
GRANT SELECT ON public.invite_win_leaderboard_events TO anon,authenticated;
REVOKE INSERT,UPDATE,DELETE ON public.invite_win_leaderboard_events FROM anon,authenticated,PUBLIC;

CREATE OR REPLACE FUNCTION public.publish_invite_win_leaderboard_event()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_count integer;
BEGIN
  IF NEW.status='registered' AND (TG_OP='INSERT' OR OLD.status IS DISTINCT FROM 'registered') THEN
    SELECT count(*)::integer INTO v_count FROM public.invite_win_attributions
    WHERE campaign_id=NEW.campaign_id AND inviter_user_id=NEW.inviter_user_id
      AND status='registered' AND credited_at IS NOT NULL;
    INSERT INTO public.invite_win_leaderboard_events(campaign_id,inviter_user_id,referral_count)
    VALUES(NEW.campaign_id,NEW.inviter_user_id,v_count);
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS trg_publish_invite_win_leaderboard_event ON public.invite_win_attributions;
CREATE TRIGGER trg_publish_invite_win_leaderboard_event
AFTER INSERT OR UPDATE OF status ON public.invite_win_attributions
FOR EACH ROW EXECUTE FUNCTION public.publish_invite_win_leaderboard_event();

DO $$
BEGIN
  IF NOT EXISTS(
    SELECT 1 FROM pg_publication_tables
    WHERE pubname='supabase_realtime' AND schemaname='public' AND tablename='invite_win_leaderboard_events'
  ) THEN
    ALTER PUBLICATION supabase_realtime ADD TABLE public.invite_win_leaderboard_events;
  END IF;
END
$$;
COMMIT;