import { pendingReservation } from '@/lib/reservationRequest';
import { createClient } from '@/lib/supabase/client';
import type { AssistantMutationIntent } from './intents';

export type AssistantOperation = Record<string, unknown> & { action: AssistantMutationIntent['action'] };

export async function resolveReservation(reference: string) {
  const supabase = createClient();
  const normalized = reference.toUpperCase();
  const { data, error } = await supabase
    .from('reservations')
    .select('id, tenant_id, updated_at, reservation_number, guest_name, guest_email, date, time, party_size, status, prepayment_amount, payment_status, payment_method, bizum_phone, bizum_name')
    .eq('reservation_number', normalized)
    .maybeSingle();
  if (error) throw error;
  if (!data) throw new Error(`No encuentro la reserva ${normalized}.`);
  return data;
}

export async function executeAssistantOperation(operation: AssistantOperation) {
  const supabase = createClient();
  if (operation.action === 'update_reservation' && operation.party_size && !operation.date && !operation.time) {
    const { data: id, error } = await supabase.rpc('ui_update_party_size', {
      p_id: operation.reservation_id, p_size: operation.party_size, p_seen: operation.seen,
    });
    if (error || id !== operation.reservation_id) throw new Error(error?.message ?? 'Cambio sin confirmar');
    const { data: row, error: readError } = await supabase.from('reservations')
      .select('id,reservation_number,status,table_id,group_id').eq('id', id).single();
    if (readError) throw readError;
    return row;
  }
  let request;
  if (operation.action === 'create_reservation') {
    const { data: { user } } = await supabase.auth.getUser();
    const { data: tenant } = await supabase.rpc('current_tenant_id');
    if (!user || !tenant) throw new Error('Sin perfil activo');
    request = await pendingReservation(tenant, user.id, 'voice');
  }
  const { data, error } = await supabase.rpc('assistant_execute_reservation', {
    p_operation: request ? { ...operation, request_id: request.id } : operation,
  });
  if (error?.message === 'key_reused') request?.resolveConflict();
  if (!error && data?.id) request?.acknowledge();
  if (error) throw new Error(error.message);
  return data as { id: string; reservation_number: string; status: string; table_id?: string; group_id?: string };
}

export async function loadAssistantConfiguration() {
  const supabase = createClient();
  const { data: { user } } = await supabase.auth.getUser();
  if (!user) return null;
  const { data: profile, error: profileError } = await supabase
    .from('user_profiles').select('tenant_id, role').eq('id', user.id).single();
  if (profileError) throw profileError;
  const { data: tenant, error } = await supabase
    .from('tenants').select('assistant_name, assistant_enabled').eq('id', profile.tenant_id).single();
  if (error) throw error;
  return { ...tenant, tenantId: profile.tenant_id, canConfigure: ['owner', 'manager'].includes(profile.role) };
}

export async function saveAssistantConfiguration(tenantId: string, name: string) {
  const supabase = createClient();
  const { error } = await supabase.from('tenants').update({ assistant_name: name, assistant_enabled: true }).eq('id', tenantId);
  if (error) throw error;
}
