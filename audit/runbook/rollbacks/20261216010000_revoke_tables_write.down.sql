-- Reversión de laboratorio de 20261216010000_revoke_tables_write.sql (no existe en
-- supabase/rollbacks). Restaura las políticas de init y los privilegios del remoto.
-- Reabre la escritura directa de mesas: solo en emergencia y con aprobación.
CREATE POLICY "tables_update" ON public.tables FOR UPDATE USING (room_id IN (SELECT id FROM public.rooms WHERE tenant_id = public.current_tenant_id()));
CREATE POLICY "tables_delete" ON public.tables FOR DELETE USING (room_id IN (SELECT id FROM public.rooms WHERE tenant_id = public.current_tenant_id()));
GRANT UPDATE, DELETE ON public.tables TO authenticated;  -- anon queda sin ellos si #30 ya está aplicada
NOTIFY pgrst, 'reload schema';
