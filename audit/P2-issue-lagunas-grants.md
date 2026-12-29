<!-- Borrador de issue P2. NO publicado: lo abre el PM/Líder Técnico. -->

# Título

P2 · Escrituras directas sin privilegio en bases creadas desde el repo (reservations, waiters, configuración, tenants, service_role)

# Cuerpo

## Contexto

Las migraciones del repo solo conceden a `authenticated` SELECT en las tablas de negocio (`20261215000000_service_read.sql`, `20261216100000_web_form_read_grants.sql`), y Supabase ya no expone tablas nuevas automáticamente. El remoto funciona hoy porque conserva los grants clásicos (`arwd` a authenticated). Por tanto, en un entorno creado desde el repo (local, CI o un proyecto nuevo), cada escritura directa de los clientes por PostgREST falla con **403 / 42501**, aunque existan políticas RLS que la permitirían.

La laguna de unir mesas (`table_groups` / `table_group_members`) se corrigió en la PR #35 (P0 #25). Este issue recoge las cuatro restantes y una quinta (service_role) que salió en el QA HTTP de #35. Las detectó el inventario de `audit/P0-25-grants-grupos.md` y en parte el QA #28 de la PR #31.

**Decisión (Líder Técnico, 29-12):** no conceder DML amplio en `reservations`, `waiters`, `rooms`, `table_types`, `shifts`, `tables` ni `tenants`. Los flujos se pasan a RPC `SECURITY DEFINER` con comprobación de restaurante y rol. Así el repo y el remoto quedan alineados sin abrir escritura directa.

## Lagunas

### 1. reservations (INSERT, UPDATE, DELETE)

Las políticas `reservations_insert/update/delete` existen; el grant no.

| Cliente | Flujo | Archivo:línea |
| --- | --- | --- |
| Web | Alta desde el store (y reintento sin columnas de anticipo) | `src/stores/useReservationStore.ts:215`, `:243` |
| Web | Edición de reserva (y reintento) | `src/stores/useReservationStore.ts:285`, `:309` |
| Web | Borrado de reserva | `src/stores/useReservationStore.ts:330` |
| Web | Cancelar reserva vencida desde la alerta | `src/app/page.tsx:318` |
| Web (servidor, sesión del usuario) | Marcar anticipo pendiente | `src/app/actions/emails.ts:335` |
| Android | Actualizar reserva | `android-native/.../data/repository/ReservationRepository.kt:54` |

Riesgo de conceder UPDATE directo: se saltan las validaciones de `ui_create_reservation` (solapes, grupos, medianoche, duración) salvo que exista el trigger `guard_booking` de #21.

**Solución.** Edición con `ui_edit_reservation` y cambio de comensales con `ui_update_party_size`, ambos de #21. Cancelación y cambios de estado con `ui_transition_reservation`. Alta solo con `ui_create_reservation`. Anticipo con un RPC propio o en el servidor con `service_role` y comprobación de restaurante. Eliminar el borrado directo o sustituirlo por la cancelación.

### 2. waiters (INSERT, UPDATE, DELETE)

| Cliente | Flujo | Archivo:línea |
| --- | --- | --- |
| Web | Editar, crear y borrar camareros | `src/app/dashboard/staff/page.tsx:102`, `:124`, `:153` |
| Android | Crear y editar camareros | `android-native/.../data/repository/WaiterRepository.kt:18`, `:29`, `:44` |

La política `waiters_all` (FOR ALL) deja gestionar la plantilla a cualquier miembro activo del restaurante, incluidos los camareros.

**Solución.** Un RPC `ui_upsert_waiter` / `ui_delete_waiter`, o el patrón de `ui_upsert_*`, limitado a owner/manager. Después, restringir `waiters_all` a lectura para el resto de roles.

### 3. Configuración: rooms, table_types, shifts (INSERT, UPDATE, DELETE) y tables (INSERT)

| Cliente | Flujo | Archivo:línea |
| --- | --- | --- |
| Web | Ajustes: salas, tipos de mesa y turnos | `src/app/dashboard/settings/page.tsx:50`, `:56`, `:64`, `:78`, `:84`, `:92`, `:106`, `:112`, `:120` |
| Web | Editor de plano: crear y editar salas, tipos y mesas | `src/stores/useFloorStore.ts:161`, `:183`, `:201`, `:209`, `:222`, `:330` |
| Web (servidor, sesión del usuario) | Importar plano | `src/app/actions/layoutParser.ts:266`, `:311`, `:393` |
| Web | Mover, editar y borrar mesas (UPDATE/DELETE de `tables`, **revocado a propósito** en `20261216010000`; también falla en el remoto) | `src/stores/useFloorStore.ts:300`, `:318`, `:348`, `:399`, `:445`, `:471` |

Android ya usa `ui_upsert_room`, `ui_upsert_table_type`, `ui_upsert_shift` y `ui_delete_table_type` (`SettingsRepository.kt`).

**Solución.** Pasar la web a los RPC `ui_upsert_*` existentes y añadir los que falten (borrar sala y turno, y crear, mover y borrar mesa), con comprobación de rol. No conceder DML directo.

### 4. tenants (SELECT, UPDATE)

No hay ningún grant en el repo. Las políticas `tenant_select_restricted` y `tenant_update_restricted` existen.

| Cliente | Flujo | Archivo:línea |
| --- | --- | --- |
| Web | Leer y guardar ajustes del restaurante | `src/app/dashboard/settings/page.tsx:179`, `:219`, `:253` |
| Web (servidor) | Facturación (lecturas) | `src/app/dashboard/billing/actions.ts:29`, `:66`, `:156` |
| Web (servidor) | Callback OAuth de Google (guardar tokens) | `src/app/api/auth/google/callback/route.ts:59` |
| Web | Asistente: leer y activar nombre | `src/lib/assistant/reservations.ts:34`, `:41` |
| Web (servidor) | Chat del asistente y correo | `src/app/api/assistant/chat/route.ts:36`, `src/app/actions/emails.ts:45` |

La tabla contiene secretos (`stripe_secret_key`, credenciales SMTP, clave de Gemini, tokens de Google). Un `GRANT SELECT` de tabla completa los expondría a cualquier usuario del restaurante.

**Solución.** Lecturas con `ui_get_settings` (o grants por columna solo para las no sensibles) y escrituras con `ui_update_tenant_settings`, ampliado con los campos que falten. Los secretos (OAuth, Stripe) solo en el servidor con `service_role`.

### 5. service_role sin privilegios en ninguna tabla de public (hallazgo del QA HTTP de #35)

En la pila Supabase local construida desde el repo, `service_role` solo tiene `Dxtm` (TRUNCATE/REFERENCES/TRIGGER/MAINTAIN) y ningún SELECT, INSERT, UPDATE ni DELETE en las 11 tablas de `public`. Ninguna migración se los concede. `BYPASSRLS` no sustituye al privilegio de tabla, así que el cliente admin del servidor fallaría con 42501:

| Flujo | Archivo:línea |
| --- | --- |
| Registro de restaurante (tenant, perfil, sala, tipos, mesas, turnos) | `src/app/actions/auth.ts:64`, `:83`, `:101`, `:117`, `:136`, `:150` |
| Pagos y anticipos | `src/app/actions/payments.ts:8`, `:22`, `:87` |
| Webhook de Stripe | `src/app/api/webhooks/stripe/route.ts:36` |
| Facturación (actualización) | `src/app/dashboard/billing/actions.ts:97` |

No se ha cambiado nada (queda fuera de #35). **Propuesta para decidir:** concederlos explícitamente a `service_role`, que es solo de servidor, en las tablas que usan estos flujos. El remoto ya los tiene por los grants clásicos.

## Criterios de aceptación

- En una base construida solo con las migraciones del repo, los flujos de la tabla funcionan en web y Android sin conceder INSERT/UPDATE/DELETE directo en esas tablas, y `tenants` no se puede leer entero.
- Pruebas SQL (y HTTP contra PostgREST local) con dos restaurantes ficticios: cada RPC rechaza los cruces entre restaurantes, los roles no autorizados y anon.
- El remoto no cambia de comportamiento. Cuando estén todos los flujos en RPC, se revisa si retirar los grants clásicos del remoto (otra tarea).

## Referencias

PR #30 (aislamiento), PR #35 (grants de grupos), PR #21 (RPC de edición), QA #28 de la PR #31, `audit/P0-25-grants-grupos.md`.
