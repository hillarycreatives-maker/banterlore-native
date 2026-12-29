-- Event trigger functions are internal database hooks, never PostgREST RPC endpoints.
-- Remove unnecessary client-role EXECUTE grants while preserving owner/service_role access.
DO $$
DECLARE
  v_function record;
BEGIN
  FOR v_function IN
    SELECT p.oid::regprocedure AS signature
    FROM pg_proc p
    JOIN pg_namespace n ON n.oid = p.pronamespace
    WHERE n.nspname = 'public'
      AND p.prosecdef
      AND p.prorettype = 'event_trigger'::regtype
      AND EXISTS (
        SELECT 1 FROM pg_event_trigger e WHERE e.evtfoid = p.oid
      )
  LOOP
    EXECUTE format(
      'REVOKE EXECUTE ON FUNCTION %s FROM PUBLIC, anon, authenticated',
      v_function.signature
    );
  END LOOP;
END
$$;
