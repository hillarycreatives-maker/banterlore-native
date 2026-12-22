-- The unified notification model stores event_type, while older clients still read type.
-- Populate the legacy NOT NULL column from event_type on every modern insert.
CREATE OR REPLACE FUNCTION public.set_notification_legacy_type()
RETURNS trigger
LANGUAGE plpgsql
SET search_path TO 'pg_catalog', 'public'
AS $function$
BEGIN
  IF NEW.type IS NULL OR btrim(NEW.type) = '' THEN
    NEW.type := COALESCE(NULLIF(btrim(NEW.event_type), ''), 'activity');
  END IF;
  RETURN NEW;
END;
$function$;

DROP TRIGGER IF EXISTS trg_set_notification_legacy_type ON public.notifications;

CREATE TRIGGER trg_set_notification_legacy_type
BEFORE INSERT ON public.notifications
FOR EACH ROW
EXECUTE FUNCTION public.set_notification_legacy_type();
