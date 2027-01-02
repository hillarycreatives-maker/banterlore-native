-- Private identity-document storage for badge verification.
-- The badge-identity-storage Edge Function previously required Cloudflare R2
-- secrets that were never configured, so every ID upload failed with
-- "Private identity storage is not configured". Identity documents now live
-- in a private Supabase Storage bucket: no public access, owners can only
-- touch their own identity-documents/<uid>/ folder, and only the super
-- admin can read/delete other users' documents (Edge Function also audits
-- admin views). Signed upload/download URLs are issued by the Edge
-- Function with the service role after its own auth/ownership checks.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
  'banterlore-private-identity',
  'banterlore-private-identity',
  false,
  10485760,
  array['image/jpeg', 'image/png', 'application/pdf']
)
on conflict (id) do update
  set public = false,
      file_size_limit = excluded.file_size_limit,
      allowed_mime_types = excluded.allowed_mime_types;

drop policy if exists identity_owner_insert on storage.objects;
create policy identity_owner_insert on storage.objects
  for insert to authenticated
  with check (
    bucket_id = 'banterlore-private-identity'
    and (storage.foldername(name))[1] = 'identity-documents'
    and (storage.foldername(name))[2] = auth.uid()::text
  );

drop policy if exists identity_owner_select on storage.objects;
create policy identity_owner_select on storage.objects
  for select to authenticated
  using (
    bucket_id = 'banterlore-private-identity'
    and (
      ((storage.foldername(name))[1] = 'identity-documents'
        and (storage.foldername(name))[2] = auth.uid()::text)
      or public.bl_is_super_admin()
    )
  );

drop policy if exists identity_owner_update on storage.objects;
create policy identity_owner_update on storage.objects
  for update to authenticated
  using (
    bucket_id = 'banterlore-private-identity'
    and (storage.foldername(name))[1] = 'identity-documents'
    and (storage.foldername(name))[2] = auth.uid()::text
  )
  with check (
    bucket_id = 'banterlore-private-identity'
    and (storage.foldername(name))[1] = 'identity-documents'
    and (storage.foldername(name))[2] = auth.uid()::text
  );

drop policy if exists identity_owner_delete on storage.objects;
create policy identity_owner_delete on storage.objects
  for delete to authenticated
  using (
    bucket_id = 'banterlore-private-identity'
    and (
      ((storage.foldername(name))[1] = 'identity-documents'
        and (storage.foldername(name))[2] = auth.uid()::text)
      or public.bl_is_super_admin()
    )
  );
