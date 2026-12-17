-- Tenant visibility remains governed by the existing SELECT policies.
GRANT SELECT ON public.rooms, public.tables, public.shifts, public.reservations
TO authenticated;
