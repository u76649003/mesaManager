-- Table status changes go through public.ui_set_table_status (SECURITY DEFINER).
-- Close the direct write path opened by init.sql policies and the default
-- Supabase grants on public.tables.
DROP POLICY IF EXISTS tables_update ON public.tables;
DROP POLICY IF EXISTS tables_delete ON public.tables;

REVOKE UPDATE, DELETE ON public.tables FROM authenticated, anon;

NOTIFY pgrst, 'reload schema';
