-- One durable Stripe attempt per reservation. A confirmed payment remains bound
-- even if a stale assistant or form submits another "pending" update.
CREATE TABLE public.stripe_deposit_observations (
  account text NOT NULL,
  reservation_id uuid NOT NULL,
  session_id text NOT NULL,
  intent text,
  amount bigint,
  currency text,
  payment_status text NOT NULL,
  observed_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (account, session_id, payment_status)
);
ALTER TABLE public.stripe_deposit_observations ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.stripe_deposit_observations FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE ON public.stripe_deposit_observations TO service_role;

ALTER TABLE public.reservations
  ADD COLUMN stripe_legacy_pending boolean NOT NULL DEFAULT false,
  ADD COLUMN stripe_attempt uuid UNIQUE,
  ADD COLUMN stripe_expires_at bigint,
  ADD COLUMN stripe_scope text,
  ADD COLUMN stripe_session text UNIQUE,
  ADD COLUMN stripe_intent text UNIQUE;

-- Older sessions were issued without a database claim. Freeze their terms.
UPDATE public.reservations SET stripe_legacy_pending = true
WHERE is_prepayment AND coalesce(payment_method,'online') = 'online' AND payment_status = 'pending';

CREATE FUNCTION public.guard_reservation_checkout() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF TG_OP <> 'INSERT' AND (OLD.stripe_attempt IS NOT NULL OR OLD.stripe_intent IS NOT NULL OR
      (OLD.is_prepayment AND coalesce(OLD.payment_method,'online') = 'online'
        AND OLD.payment_status IN ('pending','paid'))) THEN
    IF TG_OP = 'DELETE' THEN RAISE EXCEPTION 'Keep the deposit audit trail'; END IF;
    IF OLD.status IS DISTINCT FROM NEW.status AND (
      (OLD.payment_status = 'pending' AND NOT (
        current_user = 'service_role' AND OLD.status = 'pending' AND
        ((NEW.status = 'confirmed' AND NEW.stripe_intent IS NOT NULL AND NEW.payment_status = 'paid')
          OR (NEW.status = 'cancelled' AND NEW.stripe_session IS NULL AND NEW.stripe_attempt IS NULL))
      )) OR (OLD.payment_status = 'paid' AND NEW.status IN ('cancelled', 'pending'))
    ) THEN RAISE EXCEPTION 'Reconcile Stripe before changing reservation status'; END IF;
  END IF;
  IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
  IF current_user NOT IN ('service_role', 'postgres') AND (
    (TG_OP = 'UPDATE' AND NEW.stripe_legacy_pending IS DISTINCT FROM OLD.stripe_legacy_pending) OR
    NEW.stripe_attempt IS DISTINCT FROM OLD.stripe_attempt OR
    NEW.stripe_expires_at IS DISTINCT FROM OLD.stripe_expires_at OR
    NEW.stripe_scope IS DISTINCT FROM OLD.stripe_scope OR
    NEW.stripe_session IS DISTINCT FROM OLD.stripe_session OR
    NEW.stripe_intent IS DISTINCT FROM OLD.stripe_intent
  ) THEN
    RAISE EXCEPTION 'Checkout is server-managed';
  END IF;
  IF TG_OP = 'UPDATE' AND (OLD.stripe_attempt IS NOT NULL OR OLD.stripe_intent IS NOT NULL OR
      (OLD.is_prepayment AND coalesce(OLD.payment_method,'online') = 'online'
       AND OLD.payment_status IN ('pending','paid'))) AND (
    NEW.id IS DISTINCT FROM OLD.id OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id OR
    ((OLD.stripe_legacy_pending OR OLD.stripe_attempt IS NOT NULL OR OLD.payment_status = 'paid') AND (
      NEW.prepayment_amount IS DISTINCT FROM OLD.prepayment_amount OR
      NEW.is_prepayment IS DISTINCT FROM OLD.is_prepayment OR
      coalesce(NEW.payment_method,'online') IS DISTINCT FROM coalesce(OLD.payment_method,'online')
    )) OR
    (NEW.payment_status IS DISTINCT FROM OLD.payment_status AND
      (OLD.stripe_intent IS NOT NULL OR NEW.stripe_intent IS NULL))
  ) THEN
    RAISE EXCEPTION 'Cannot replace an active or paid deposit';
  END IF;
  RETURN NEW;
END;
$$;

CREATE TRIGGER guard_reservation_checkout BEFORE INSERT OR UPDATE OR DELETE ON public.reservations
FOR EACH ROW EXECUTE FUNCTION public.guard_reservation_checkout();
NOTIFY pgrst, 'reload schema';
