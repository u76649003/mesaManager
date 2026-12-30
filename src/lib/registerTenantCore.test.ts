import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  MSG_CONFIRM_EMAIL,
  MSG_EMAIL_EXISTS,
  MSG_EMAIL_PENDING,
  MSG_PROFILE_ERROR,
  isObfuscatedExistingUser,
  registerTenantCore,
  signUpErrorMessage,
  type RegisterInput,
} from './registerTenantCore';

// Texto técnico que nunca debe llegar al formulario (F3: "violates foreign key constraint").
const RAW = /violates|foreign key|user_profiles|duplicate key|23503|23505|already registered|not confirmed/i;

const INPUT: RegisterInput = {
  email: 'dueno@example.test',
  password: 'Prueba-1234!',
  restaurantName: 'Restaurante Ficticio',
  restaurantSlug: 'restaurante-ficticio',
  ownerName: 'Dueño Ficticio',
};

type Call = { table: string; op: string; payload?: unknown; filter?: [string, unknown] };
type Err = { code?: string; message?: string; status?: number } | null;

/**
 * Doble mínimo de Supabase: signUp configurable, una tabla user_profiles en memoria (con la FK a
 * auth.users y la PK) y registro de todas las escrituras y borrados de usuarios.
 */
function fakeSupabase(opts: {
  signUp: { data: { user: unknown; session: unknown }; error: Err };
  authUsers?: string[];
  profiles?: string[];
  tenantError?: Err;
}) {
  const calls: Call[] = [];
  const deletedUsers: string[] = [];
  const authUsers = new Set(opts.authUsers ?? []);
  const profiles = new Set(opts.profiles ?? []);
  let signInCalls = 0;

  const from = (table: string) => ({
    select: () => ({
      eq: (_col: string, value: string) => ({
        maybeSingle: async () => {
          calls.push({ table, op: 'select', filter: ['id', value] });
          return { data: table === 'user_profiles' && profiles.has(value) ? { id: value } : null, error: null };
        },
      }),
    }),
    insert: (payload: Record<string, unknown> | Record<string, unknown>[]) => {
      calls.push({ table, op: 'insert', payload });
      let error: Err = null;
      if (table === 'tenants' && opts.tenantError) error = opts.tenantError;
      if (table === 'user_profiles') {
        const id = (payload as { id: string }).id;
        if (!authUsers.has(id)) {
          error = { code: '23503', message: 'insert or update on table "user_profiles" violates foreign key constraint "user_profiles_id_fkey"' };
        } else if (profiles.has(id)) {
          error = { code: '23505', message: 'duplicate key value violates unique constraint "user_profiles_pkey"' };
        } else {
          profiles.add(id);
        }
      }
      const row = Array.isArray(payload)
        ? payload.map((p, i) => ({ ...p, id: `${table}-${i}` }))
        : { ...payload, id: `${table}-1` };
      const result = { data: error ? null : row, error };
      return {
        select: () => ({ single: async () => result, then: (r: (v: unknown) => void) => r(result) }),
        then: (r: (v: unknown) => void) => r(result),
      };
    },
    delete: () => ({
      eq: async (col: string, value: unknown) => {
        calls.push({ table, op: 'delete', filter: [col, value] });
        return { error: null };
      },
    }),
  });

  const supabase = {
    auth: {
      signUp: async () => opts.signUp,
      signInWithPassword: async () => {
        signInCalls++;
        return { error: null };
      },
    },
  };
  const admin = {
    from,
    auth: {
      admin: {
        deleteUser: async (id: string) => {
          deletedUsers.push(id);
          if (!authUsers.has(id)) return { error: { message: 'User not found' } };
          authUsers.delete(id);
          profiles.delete(id); // ON DELETE CASCADE de user_profiles.id
          return { error: null };
        },
      },
    },
  };

  const writes = () => calls.filter((c) => c.op !== 'select');
  return { deps: { supabase, admin }, calls, writes, deletedUsers, profiles, signIns: () => signInCalls };
}

const realUser = (id: string) => ({ id, identities: [{ id: 'identity' }] });

test('F3: correo ya registrado y confirmado (usuario ofuscado) → mensaje claro y nada creado ni borrado', async () => {
  const fake = fakeSupabase({
    // Lo que devuelve Supabase con la confirmación activa: id inventado y sin identidades.
    signUp: { data: { user: { id: 'id-falso', identities: [] }, session: null }, error: null },
    authUsers: ['id-real-existente'],
  });
  const result = await registerTenantCore(fake.deps, INPUT);
  assert.deepEqual(result, { error: MSG_EMAIL_EXISTS });
  assert.doesNotMatch(MSG_EMAIL_EXISTS, RAW);
  assert.deepEqual(fake.writes(), [], 'no se crea ni se borra ningún tenant');
  assert.deepEqual(fake.deletedUsers, [], 'no se llama a deleteUser con el id falso');
});

test('#81: correo nuevo con confirmación activa → crea restaurante y perfil y pide confirmar el correo', async () => {
  const fake = fakeSupabase({
    signUp: { data: { user: realUser('nuevo'), session: null }, error: null },
    authUsers: ['nuevo'],
  });
  const result = await registerTenantCore(fake.deps, INPUT);
  assert.deepEqual(result, { notice: MSG_CONFIRM_EMAIL });
  assert.ok(fake.profiles.has('nuevo'), 'el perfil owner queda creado');
  const inserted = fake.writes().filter((c) => c.op === 'insert').map((c) => c.table);
  assert.deepEqual(inserted, ['tenants', 'user_profiles', 'rooms', 'table_types', 'tables', 'shifts']);
  assert.equal(fake.writes().filter((c) => c.op === 'delete').length, 0);
  assert.deepEqual(fake.deletedUsers, []);
  assert.equal(fake.signIns(), 0, 'sin sesión no se intenta iniciar sesión (fallaría: Email not confirmed)');
});

test('repetir el registro antes de confirmar → no borra al usuario ni su restaurante del primer alta', async () => {
  const fake = fakeSupabase({
    // Supabase devuelve el usuario real (sin confirmar) que ya tiene perfil del primer registro.
    signUp: { data: { user: realUser('pendiente'), session: null }, error: null },
    authUsers: ['pendiente'],
    profiles: ['pendiente'],
  });
  const result = await registerTenantCore(fake.deps, INPUT);
  assert.deepEqual(result, { error: MSG_EMAIL_PENDING });
  assert.deepEqual(fake.writes(), [], 'no crea un segundo tenant');
  assert.deepEqual(fake.deletedUsers, [], 'antes se borraba al usuario y el CASCADE se llevaba su perfil');
  assert.ok(fake.profiles.has('pendiente'));
});

test('sin confirmación de correo (sesión inmediata) → ok, inicia sesión y la action redirige', async () => {
  const fake = fakeSupabase({
    signUp: { data: { user: realUser('directo'), session: { access_token: 'x' } }, error: null },
    authUsers: ['directo'],
  });
  const result = await registerTenantCore(fake.deps, INPUT);
  assert.deepEqual(result, { ok: true });
  assert.equal(fake.signIns(), 1);
  assert.ok(fake.profiles.has('directo'));
});

test('sin confirmación y correo existente: el error de signUp se traduce', async () => {
  const fake = fakeSupabase({
    signUp: { data: { user: null, session: null }, error: { code: 'user_already_exists', message: 'User already registered', status: 422 } },
  });
  const result = await registerTenantCore(fake.deps, INPUT);
  assert.deepEqual(result, { error: MSG_EMAIL_EXISTS });
  assert.deepEqual(fake.writes(), []);
});

test('slug repetido → limpia el usuario recién creado y muestra el mensaje del slug', async () => {
  const fake = fakeSupabase({
    signUp: { data: { user: realUser('nuevo'), session: null }, error: null },
    authUsers: ['nuevo'],
    tenantError: { code: '23505', message: 'duplicate key value violates unique constraint "tenants_slug_key"' },
  });
  const result = await registerTenantCore(fake.deps, INPUT);
  assert.deepEqual(result, { error: 'Ya existe un restaurante con esa dirección web (slug). Elige otra.' });
  assert.deepEqual(fake.deletedUsers, ['nuevo']);
});

test('fallo del perfil (no por duplicado) → limpia tenant y usuario y no muestra el error de Postgres', async () => {
  const fake = fakeSupabase({
    // id real en signUp pero ausente en auth.users: fuerza el error de FK del perfil.
    signUp: { data: { user: realUser('raro'), session: null }, error: null },
    authUsers: [],
  });
  const result = await registerTenantCore(fake.deps, INPUT);
  assert.deepEqual(result, { error: MSG_PROFILE_ERROR });
  assert.doesNotMatch(MSG_PROFILE_ERROR, RAW);
  assert.deepEqual(
    fake.writes().filter((c) => c.op === 'delete'),
    [{ table: 'tenants', op: 'delete', filter: ['id', 'tenants-1'] }],
  );
  assert.deepEqual(fake.deletedUsers, ['raro']);
});

test('perfil duplicado por carrera → limpia el tenant pero NO borra al usuario', async () => {
  const fake = fakeSupabase({
    signUp: { data: { user: realUser('carrera'), session: null }, error: null },
    authUsers: ['carrera'],
  });
  // Otro registro crea el perfil justo después de la comprobación.
  const origFrom = fake.deps.admin.from;
  fake.deps.admin.from = (table: string) => {
    const q = origFrom(table);
    if (table === 'tenants') {
      const insert = q.insert;
      q.insert = (p: Record<string, unknown> | Record<string, unknown>[]) => {
        fake.profiles.add('carrera');
        return insert(p);
      };
    }
    return q;
  };
  const result = await registerTenantCore(fake.deps, INPUT);
  assert.deepEqual(result, { error: MSG_EMAIL_PENDING });
  assert.deepEqual(fake.deletedUsers, []);
  assert.ok(fake.writes().some((c) => c.table === 'tenants' && c.op === 'delete'));
});

test('isObfuscatedExistingUser solo es cierto con identities = []', () => {
  assert.equal(isObfuscatedExistingUser({ identities: [] }), true);
  assert.equal(isObfuscatedExistingUser({ identities: [{}] }), false);
  assert.equal(isObfuscatedExistingUser({}), false);
  assert.equal(isObfuscatedExistingUser(null), false);
});

test('signUpErrorMessage traduce los errores habituales y nunca devuelve el texto técnico', () => {
  const cases: [Err, RegExp][] = [
    [{ message: 'User already registered' }, /ya está registrado/],
    [{ code: 'weak_password', message: 'Password should be at least 6 characters.' }, /contraseña/],
    [{ code: 'email_address_invalid', message: 'Email address "x@example.com" is invalid' }, /correo no es válido/],
    [{ message: 'For security purposes, you can only request this after 3 seconds.', status: 429 }, /Espera/],
    [{ code: 'signup_disabled', message: 'Signups not allowed for this instance' }, /desactivado/],
    [{ message: 'boom' }, /No se pudo registrar/],
    [null, /No se pudo registrar/],
  ];
  for (const [err, expected] of cases) {
    const msg = signUpErrorMessage(err);
    assert.match(msg, expected);
    assert.doesNotMatch(msg, /already|Password should|invalid|security purposes|Signups/);
  }
});
