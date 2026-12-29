-- Remove unnecessary client EXECUTE grants from SECURITY DEFINER trigger functions.
-- Trigger functions are invoked by PostgreSQL triggers, not by PostgREST RPC.
-- Existing triggers continue to execute as their function owner; this only prevents
-- direct client-role invocation and removes false-positive public EXECUTE exposure.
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
      AND p.prorettype = 'trigger'::regtype
      AND EXISTS (
        SELECT 1
        FROM pg_trigger t
        WHERE t.tgfoid = p.oid
          AND NOT t.tgisinternal
      )
  LOOP
    EXECUTE format(
      'REVOKE EXECUTE ON FUNCTION %s FROM PUBLIC, anon, authenticated',
      v_function.signature
    );
  END LOOP;
END
$$;

-- Post-deployment verification: no SECURITY DEFINER trigger function attached
-- to a user table remains executable by anon or authenticated.
