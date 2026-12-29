// Alta de reservas idempotente desde la web (#28).
//
// Cada intento de alta lleva un `request_id` estable que se guarda en el
// dispositivo hasta que el servidor confirma la reserva. Si la respuesta se
// pierde, el reintento reutiliza la misma clave. Un servidor con soporte de
// claves (contrato descrito en la PR, pendiente de #25) devuelve la misma
// reserva o 409 si la clave llega con otro cuerpo. El servidor actual ignora
// la clave; por eso, antes de repetir, el cliente busca la reserva que su
// propio intento anterior pudo crear y la reutiliza en vez de duplicarla.

export type ReservationRequestPayload = {
  guest_name: string;
  party_size: number;
  date: string;
  time: string;
  duration_minutes: number;
  table_id: string | null;
  group_id: string | null;
  [key: string]: unknown;
};

export type ReservationRow = {
  id: string;
  guest_name: string;
  party_size: number;
  date: string;
  time: string;
  duration_minutes: number;
  table_id?: string | null;
  group_id?: string | null;
  status?: string;
  created_at?: string;
  [key: string]: unknown;
};

export type RpcError = { message?: string; code?: string; details?: string | null } | null;
export type RpcResult = { data: unknown; error: RpcError; status?: number };

export type CreateOutcome =
  | { kind: 'created'; row: ReservationRow; reconciled: boolean; attempts: number }
  | { kind: 'conflict'; reason: 'key_reused' | 'table_conflict'; attempts: number }
  | {
      kind: 'failed';
      retryable: boolean;
      message: string;
      attempts: number;
      /**
       * El alta pudo guardarse y no se ha podido comprobar. No se ha vuelto a
       * enviar: repetir sin saberlo duplicaría la reserva con el servidor actual.
       */
      unverified?: boolean;
    };

/** Resultado de buscar la reserva de un intento anterior. Un error de lectura no es "no existe". */
export type CheckResult =
  | { kind: 'found'; row: ReservationRow }
  | { kind: 'absent' }
  | { kind: 'unknown'; message: string };

export const CHECK_ATTEMPTS = 3;

export const DURATION_MIN = 15;
export const DURATION_MAX = 720;

/** Fallos de red, timeouts y 5xx: el alta pudo llegar o no; se puede repetir. */
export function isTransient(error: RpcError, status?: number): boolean {
  if (!error) return false;
  if (status === 408 || status === 429 || (status !== undefined && status >= 500)) return true;
  const msg = `${error.message ?? ''} ${error.details ?? ''}`.toLowerCase();
  if (status === 0 || status === undefined) {
    if (!error.code) return true;
  }
  return /failed to fetch|networkerror|network request failed|load failed|timeout|timed out|econnreset|fetch failed|aborted/.test(msg);
}

/** Misma clave con otro cuerpo (contrato PT409 / HTTP 409 del servidor con claves). */
export function isKeyConflict(error: RpcError, status?: number): boolean {
  if (!error) return false;
  if (error.code === 'PT409') return true;
  const msg = error.message ?? '';
  if (/key_reused/.test(msg)) return true;
  return status === 409 && !/table_conflict/.test(msg);
}

export function isTableConflict(error: RpcError): boolean {
  return !!error && /table_conflict/.test(error.message ?? '');
}

export function normalizeTime(t: string): string {
  // "14:00", "14:00:00" y "14:00:00.000" representan la misma franja.
  const [h = '0', m = '0'] = t.split(':');
  return `${h.padStart(2, '0')}:${m.padStart(2, '0')}`;
}

/** Huella estable del cuerpo, sin la clave. Sirve para detectar cambios entre reintentos. */
export function fingerprint(payload: Record<string, unknown>): string {
  const { request_id: _ignored, ...rest } = payload;
  const keys = Object.keys(rest).sort();
  return JSON.stringify(keys.map((k) => [k, rest[k] ?? null]));
}

/** ¿Es esta fila la reserva que creó un intento anterior con este cuerpo? */
export function matchesPayload(row: ReservationRow, p: ReservationRequestPayload): boolean {
  if (row.status === 'cancelled') return false;
  return (
    row.guest_name.trim() === p.guest_name.trim() &&
    Number(row.party_size) === Number(p.party_size) &&
    row.date === p.date &&
    normalizeTime(row.time) === normalizeTime(p.time) &&
    Number(row.duration_minutes) === Number(p.duration_minutes) &&
    (row.table_id ?? null) === (p.table_id ?? null) &&
    (row.group_id ?? null) === (p.group_id ?? null)
  );
}

export function validateDuration(minutes: number): string | null {
  if (!Number.isInteger(minutes) || minutes < DURATION_MIN || minutes > DURATION_MAX) {
    return `La duración debe estar entre ${DURATION_MIN} y ${DURATION_MAX} minutos.`;
  }
  return null;
}

export function backoffMs(attempt: number): number {
  return Math.min(4000, 500 * 2 ** (attempt - 1));
}

export type CreateDeps = {
  rpc: (payload: Record<string, unknown>) => Promise<RpcResult>;
  /** Reservas candidatas creadas desde `since` con la misma fecha, hora y cliente. */
  findExisting: (payload: ReservationRequestPayload, since: string) => Promise<ReservationRow[]>;
  sleep?: (ms: number) => Promise<void>;
};

export type CreateOptions = {
  requestId: string;
  startedAt: string;
  /** Cuerpo enviado en un intento anterior sin confirmar con esta misma clave. */
  previousBody?: ReservationRequestPayload;
  maxAttempts?: number;
};

export async function createReservationWithRetry(
  deps: CreateDeps,
  payload: ReservationRequestPayload,
  opts: CreateOptions,
): Promise<CreateOutcome> {
  const { requestId, startedAt, previousBody, maxAttempts = 3 } = opts;
  const sleep = deps.sleep ?? ((ms: number) => new Promise((r) => setTimeout(r, ms)));
  // Un intento previo sin confirmar pudo crear la reserva sin que lo sepamos.
  let uncertain = previousBody !== undefined;

  // Comprueba si un intento anterior ya creó la reserva. Solo repite la lectura
  // (nunca el alta) y distingue "no existe" de "no se ha podido leer".
  const check = async (body: ReservationRequestPayload): Promise<CheckResult> => {
    let message = 'No se ha podido comprobar el alta';
    for (let i = 1; i <= CHECK_ATTEMPTS; i++) {
      try {
        const rows = await deps.findExisting(body, startedAt);
        const row = rows.find((r) => matchesPayload(r, body));
        return row ? { kind: 'found', row } : { kind: 'absent' };
      } catch (e) {
        message = e instanceof Error ? e.message : String((e as { message?: string })?.message ?? e);
        if (i < CHECK_ATTEMPTS) await sleep(backoffMs(i));
      }
    }
    return { kind: 'unknown', message };
  };
  const unverified = (attempts: number): CreateOutcome => ({
    kind: 'failed',
    retryable: true,
    unverified: true,
    message: 'No se ha podido comprobar si el alta se guardó',
    attempts,
  });

  // La clave ya se usó con otros datos y ese alta existe: equivale al 409 del servidor.
  if (previousBody && fingerprint(previousBody) !== fingerprint(payload)) {
    const prev = await check(previousBody);
    if (prev.kind === 'found') return { kind: 'conflict', reason: 'key_reused', attempts: 0 };
    if (prev.kind === 'unknown') return unverified(0);
  }

  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    if (uncertain) {
      // Un alta en duda solo se repite si la comprobación confirma que no existe.
      const prior = await check(payload);
      if (prior.kind === 'found') return { kind: 'created', row: prior.row, reconciled: true, attempts: attempt - 1 };
      if (prior.kind === 'unknown') return unverified(attempt - 1);
    }

    let result: RpcResult;
    try {
      result = await deps.rpc({ ...payload, request_id: requestId });
    } catch (e) {
      result = { data: null, error: { message: e instanceof Error ? e.message : String(e) } };
    }
    const { data, error, status } = result;

    if (!error && data && typeof data === 'object') {
      return { kind: 'created', row: data as ReservationRow, reconciled: false, attempts: attempt };
    }
    if (isKeyConflict(error, status)) {
      return { kind: 'conflict', reason: 'key_reused', attempts: attempt };
    }
    if (isTableConflict(error)) {
      // Sin claves en el servidor, nuestro propio alta perdida choca consigo misma.
      if (uncertain) {
        const prior = await check(payload);
        if (prior.kind === 'found') return { kind: 'created', row: prior.row, reconciled: true, attempts: attempt };
        if (prior.kind === 'unknown') return unverified(attempt);
      }
      return { kind: 'conflict', reason: 'table_conflict', attempts: attempt };
    }
    if (!isTransient(error, status)) {
      return { kind: 'failed', retryable: false, message: error?.message ?? 'Respuesta vacía', attempts: attempt };
    }
    uncertain = true;
    if (attempt < maxAttempts) await sleep(backoffMs(attempt));
  }

  const prior = await check(payload);
  if (prior.kind === 'found') return { kind: 'created', row: prior.row, reconciled: true, attempts: maxAttempts };
  if (prior.kind === 'unknown') return unverified(maxAttempts);
  return {
    kind: 'failed',
    retryable: true,
    message: 'Sin conexión con el servidor',
    attempts: maxAttempts,
  };
}

/* ── Clave persistente por restaurante, usuario y canal ───────────── */

export type StoredIntent = { id: string; fingerprint: string; startedAt: string; body: Record<string, unknown> };

export type KeyValueStore = {
  getItem(k: string): string | null;
  setItem(k: string, v: string): void;
  removeItem(k: string): void;
};

export function intentSlot(tenant: string, actor: string, channel: string) {
  return ['reservation-intent-v1', tenant, actor, channel].join(':');
}

/**
 * Devuelve la intención pendiente o crea una nueva. Mientras no se confirme,
 * una corrección del formulario viaja con la misma clave: el servidor con
 * claves la rechaza con 409 en lugar de crear una segunda reserva.
 */
export function claimIntent(
  store: KeyValueStore,
  slot: string,
  body: Record<string, unknown>,
  now: () => Date = () => new Date(),
  newId: () => string = () => crypto.randomUUID(),
): { intent: StoredIntent; resumed: boolean; changed: boolean } {
  const fp = fingerprint(body);
  const raw = store.getItem(slot);
  if (raw) {
    try {
      const prev = JSON.parse(raw) as StoredIntent;
      if (prev.id && prev.startedAt && prev.body) {
        return { intent: prev, resumed: true, changed: prev.fingerprint !== fp };
      }
    } catch {
      /* valor corrupto: se sustituye */
    }
  }
  const intent: StoredIntent = { id: newId(), fingerprint: fp, startedAt: now().toISOString(), body };
  store.setItem(slot, JSON.stringify(intent));
  return { intent, resumed: false, changed: false };
}

export function releaseIntent(store: KeyValueStore, slot: string, id: string) {
  const raw = store.getItem(slot);
  if (!raw) return;
  try {
    if ((JSON.parse(raw) as StoredIntent).id === id) store.removeItem(slot);
  } catch {
    store.removeItem(slot);
  }
}

/* ── Grupos de mesas ──────────────────────────────────────────────── */

export type GroupLike = { id: string; room_id: string; member_table_ids: string[]; is_active?: boolean };

/** Grupo activo con exactamente esas mesas, para reutilizarlo en vez de crear otro. */
export function findExactGroup(groups: GroupLike[], tableIds: string[]): GroupLike | undefined {
  const wanted = new Set(tableIds);
  return groups.find(
    (g) =>
      g.is_active !== false &&
      g.member_table_ids.length === wanted.size &&
      g.member_table_ids.every((id) => wanted.has(id)),
  );
}
