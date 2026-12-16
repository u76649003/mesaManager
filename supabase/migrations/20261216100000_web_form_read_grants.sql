-- Web reservation form / floor plan reads returned HTTP 403 (SQLSTATE 42501,
-- "permission denied for table ...") for authenticated users.
--
-- Cause: none of the migrations grant table privileges to the Data API roles and
-- the project no longer auto-exposes new public tables (api.auto_expose_new_tables
-- unset). The RLS policies already scope these tables to current_tenant_id(), but
-- PostgREST never reaches RLS because the base table privilege is missing.
--
-- Fix: grant read-only access to `authenticated` (never `anon`). Which rows are
-- visible is still decided by the existing tenant RLS policies:
--   user_profiles       users_select_restricted (tenant_id = current_tenant_id())
--   table_groups        groups_all              (room of current tenant)
--   table_group_members group_members_select    (group of current tenant)
--   waiters             waiters_all             (tenant_id = current_tenant_id())
--   table_types         table_types_all         (tenant_id = current_tenant_id())
--   rooms               rooms_select            (tenant_id = current_tenant_id())
-- table_group_members and table_types are embedded by the same web queries
-- (table_groups -> table_group_members, tables -> table_types) and would keep
-- failing with 403 without SELECT. rooms is required because the table_groups
-- and table_group_members policies evaluate a subquery on rooms as the caller
-- (otherwise: "permission denied for table rooms"). The rooms grant is also in
-- 20261215000000_service_read.sql (PR #12); GRANT is idempotent, so both can
-- be applied in any order. No write privileges are granted here.

GRANT SELECT ON public.user_profiles,
                public.table_groups,
                public.table_group_members,
                public.waiters,
                public.table_types,
                public.rooms
TO authenticated;
