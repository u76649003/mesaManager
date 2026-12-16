// Each standalone Stripe account signs its own endpoint. Only the default
// endpoint may dispatch subscription events.
export function signingSecret(tenant: string | null): string {
  if (tenant === null) return process.env.STRIPE_WEBHOOK_SECRET || '';
  const secrets = JSON.parse(process.env.STRIPE_TENANT_WEBHOOK_SECRETS || '{}');
  return Object.hasOwn(secrets, tenant) && typeof secrets[tenant] === 'string'
    ? secrets[tenant] : '';
}
