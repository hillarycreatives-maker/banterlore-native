-- BanterLore pre-prod finish gaps (2027-01-01, second pass)
-- Live-log residuals after 20270101235000:
--  * group_members: SELECT policy already includes anon (public groups),
--    but anon had no table grant -> permission-denied for anon/expired
--    sessions. Grant SELECT only; the policy still restricts rows.
--  * check_invite_device_eligibility(p_inviter_id, p_device_token)
--    called by JoinLanding pre-auth -> 404 (RPC never existed live).
--    Advisory only: real anti-fraud stays in invite-win-attribution /
--    invite_device_ledger writes. Returns false only on a proven match
--    (device already linked to that inviter, by raw or sha256-hex hash).
--  * get_invite_status(p_user_id) called by shipped clients -> 404
--    (only the no-arg overload existed). Caller-bound overload that
--    delegates to invite_win_get_dashboard().

grant select on public.group_members to anon;

create or replace function public.check_invite_device_eligibility(
  p_inviter_id text,
  p_device_token text
) returns boolean
language plpgsql
stable
security definer
set search_path to 'public', 'pg_temp'
as $$
declare
  v_inviter uuid;
  v_token text := nullif(btrim(coalesce(p_device_token, '')), '');
begin
  if v_token is null then
    return true;
  end if;
  begin
    v_inviter := nullif(btrim(coalesce(p_inviter_id, '')), '')::uuid;
  exception when invalid_text_representation then
    v_inviter := null;
  end;
  if v_inviter is null then
    return true;
  end if;
  return not exists (
    select 1
    from public.invite_device_ledger l
    where (l.inviter_id = v_inviter or l.linked_user_id = v_inviter)
      and l.device_hash in (
        v_token,
        encode(sha256(convert_to(v_token, 'UTF8')), 'hex')
      )
  );
end;
$$;

revoke all on function public.check_invite_device_eligibility(text, text)
  from public;
grant execute on function public.check_invite_device_eligibility(text, text)
  to anon, authenticated, service_role;

create or replace function public.get_invite_status(p_user_id uuid)
returns jsonb
language plpgsql
stable
security definer
set search_path to 'public', 'pg_temp'
as $$
begin
  if auth.uid() is null or auth.uid() <> p_user_id then
    return jsonb_build_object('error', 'Unauthorized');
  end if;
  return public.invite_win_get_dashboard();
end;
$$;

revoke all on function public.get_invite_status(uuid) from public, anon;
grant execute on function public.get_invite_status(uuid)
  to authenticated, service_role;
