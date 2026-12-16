-- One durable Stripe attempt per reservation. A confirmed payment remains bound
-- even if a stale assistant or form submits another "pending" update.
ALTER TABLE public.reservations
  ADD COLUMN stripe_attempt uuid UNIQUE,
  ADD COLUMN stripe_expires_at bigint,
  ADD COLUMN stripe_scope text,
  ADD COLUMN stripe_session text UNIQUE,
  ADD COLUMN stripe_intent text UNIQUE;

CREATE FUNCTION public.guard_reservation_checkout() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF current_user NOT IN ('service_role', 'postgres') AND (
    NEW.stripe_attempt IS DISTINCT FROM OLD.stripe_attempt OR
    NEW.stripe_expires_at IS DISTINCT FROM OLD.stripe_expires_at OR
    NEW.stripe_scope IS DISTINCT FROM OLD.stripe_scope OR
    NEW.stripe_session IS DISTINCT FROM OLD.stripe_session OR
    NEW.stripe_intent IS DISTINCT FROM OLD.stripe_intent
  ) THEN
    RAISE EXCEPTION 'Checkout is server-managed';
  END IF;
  IF TG_OP = 'UPDATE' AND OLD.stripe_attempt IS NOT NULL AND (
    NEW.tenant_id IS DISTINCT FROM OLD.tenant_id OR
    NEW.prepayment_amount IS DISTINCT FROM OLD.prepayment_amount OR
    NEW.is_prepayment IS DISTINCT FROM OLD.is_prepayment OR
    NEW.payment_method IS DISTINCT FROM OLD.payment_method OR
    (NEW.payment_status IS DISTINCT FROM OLD.payment_status AND
      (OLD.stripe_intent IS NOT NULL OR NEW.stripe_intent IS NULL))
  ) THEN
    RAISE EXCEPTION 'Cannot replace an active or paid deposit';
  END IF;
  RETURN NEW;
END;
$$;

CREATE TRIGGER guard_reservation_checkout BEFORE INSERT OR UPDATE ON public.reservations
FOR EACH ROW EXECUTE FUNCTION public.guard_reservation_checkout();
NOTIFY pgrst, 'reload schema';
