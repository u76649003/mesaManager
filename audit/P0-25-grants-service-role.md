# P0 #25 · service_role sin privilegios en bases creadas desde el repo (issue #36)

Decisión del Líder Técnico (msg_29df66e8e2a9): conceder explícitamente a `service_role` los privilegios DML y de secuencias sobre `public`, en una migración aparte con su reversión y sus pruebas.

## Causa

En una base creada solo desde el repo, `service_role` tiene únicamente TRUNCATE/REFERENCES/TRIGGER/MAINTAIN en las tablas de `public`. Esos son los privilegios por defecto de Supabase cuando las tablas no se exponen automáticamente. No tiene ningún SELECT/INSERT/UPDATE/DELETE, ni USAGE en `reservation_number_seq`. `BYPASSRLS` omite las políticas, pero no el privilegio de tabla, así que todos los flujos del cliente admin fallan con 42501:

| Flujo | Archivo:línea |
| --- | --- |
| Registro de restaurante | `src/app/actions/auth.ts:64-150` |
| Pagos y anticipos | `src/app/actions/payments.ts:8`, `:22`, `:87`, `:123` |
| Webhook de Stripe | `src/app/api/webhooks/stripe/route.ts:36` |
| Facturación | `src/app/dashboard/billing/actions.ts:97` |

El remoto funciona porque conserva los grants clásicos.

## Cambio (rama `u76649003/p0-25-grants-service-role`, apilada sobre #35)

| Fichero | Qué hace |
| --- | --- |
| `supabase/migrations/20261229030000_service_role_grants.sql` | Concede a `service_role`, y solo a él, `SELECT, INSERT, UPDATE, DELETE` en las tablas de `public` y `USAGE, SELECT` en las secuencias. Añade `ALTER DEFAULT PRIVILEGES` para los objetos futuros. Antes guarda la instantánea en `app_private.service_role_grants_20261229_snapshot`. Es idempotente. |
| `supabase/rollbacks/20261229030000_service_role_grants.down.sql` | Revoca solo lo que no existía antes: tablas, secuencias y privilegios por defecto. En el remoto no cambia nada. |
| `supabase/tests/service_role_grants.sql` | 20 casos (S1–S20) con dos restaurantes ficticios. |
| `audit/lab/run-service-role-grants.sh` (+ `.log`) | Laboratorio SQL en PostgreSQL local. |
| `audit/lab/run-postgrest-service-role.sh`, `postgrest-service-role.mjs` (+ `.log`) | QA HTTP contra PostgREST y GoTrue reales con la clave `service_role` efímera de la pila local. |
| `audit/lab/bootstrap_supabase_defaults.sql` | El laboratorio emula también los privilegios por defecto que Supabase da a `service_role` (Dxtm). |

Decisiones:

- **Sin TRUNCATE/REFERENCES/TRIGGER/MAINTAIN.** La migración no los concede. Los que ya tenga `service_role` (Supabase se los da por defecto) no los toca, ni para quitarlos ni para añadirlos.
- **Secuencias con `USAGE, SELECT`, sin `UPDATE`/setval.** El trigger de numeración solo necesita `nextval`. En Supabase local, `service_role` ya trae `UPDATE` en las secuencias por defecto. La migración no lo añade ni lo quita (se ve en el log HTTP, pasos 2 y 5). Para anon y authenticated no cambia nada: G04/G04b de #30 siguen cerrados (S15–S17 y `tenant_isolation` A1–A4).
- **`ALTER DEFAULT PRIVILEGES`.** Se añade, porque encaja con #30, que ya fija los privilegios por defecto de `public` para anon y authenticated. Sin él, cada tabla nueva volvería a fallar para el servidor. Afecta a los objetos que cree el rol que ejecuta las migraciones (`postgres` en Supabase), como en #30.
- **Límite de la reversión.** Las tablas creadas entre la migración y su reversión conservan los privilegios por defecto que recibieron, porque no estaban en la instantánea. Está documentado en el script.

## Orden de fusión

#30 → #35 → esta PR. Las versiones van en orden: 20261229000000 < 20261229020000 < 20261229030000. #32 (20261229010000) es independiente y puede ir en cualquier punto tras #30. Es compatible con #21 y con #14: #14 crea `stripe_deposit_observations` con sus propios grants a `service_role`. Si se crea después de esta migración, la cubren los privilegios por defecto; si se crea antes, el GRANT de tablas existentes.

## Pendientes

- QA independiente de la PR.
- No se ha tocado el remoto. Allí la migración no cambia nada (sección [b] del laboratorio SQL).
