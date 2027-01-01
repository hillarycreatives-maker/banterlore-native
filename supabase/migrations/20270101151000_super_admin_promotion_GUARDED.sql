-- GUARDED, DO NOT APPLY BLINDLY. Prepared 2027-01-01, not applied.
-- Decision: Admin Center access = Hillary as super_admin only.
-- Audit evidence: user_roles has exactly 1 row, role 'admin'. The new
-- Admin Center RPCs gate on role='super_admin', so Hillary must be promoted
-- BEFORE (or with) 20270101150000 or she locks herself out.
-- Fill in Hillary's auth user id below (from Supabase Auth users), verify it
-- is her account, then apply. The placeholder makes this file fail closed.

begin;

do $$
declare
  v_hillary_user_id uuid := null; -- <<< SET Hillary's auth.users id here
  v_rows int;
begin
  if v_hillary_user_id is null then
    raise exception 'Set v_hillary_user_id to Hillary''s auth user id before applying';
  end if;
  update public.user_roles set role = 'super_admin'
   where user_id = v_hillary_user_id and role in ('admin','super_admin');
  get diagnostics v_rows = row_count;
  if v_rows <> 1 then
    raise exception 'Expected exactly 1 role row for Hillary, updated %', v_rows;
  end if;
end $$;

-- Verify after apply (expect exactly one row, Hillary):
-- select user_id, role from public.user_roles order by role;

commit;
