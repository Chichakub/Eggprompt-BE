-- Only the trusted Spring backend accesses this token revocation store.
-- Do not add browser-role policies or FORCE ROW LEVEL SECURITY here:
-- the existing backend connects as the table-owning postgres role.
ALTER TABLE public.revoked_tokens ENABLE ROW LEVEL SECURITY;
REVOKE ALL PRIVILEGES ON TABLE public.revoked_tokens FROM PUBLIC, anon, authenticated;
