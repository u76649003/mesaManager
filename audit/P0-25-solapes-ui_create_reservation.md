# P0 #25 / #28 · ui_create_reservation: solapes, medianoche y duración

Rama `u76649003/p0-25-reservas-solapes`, apilada sobre #30 (`ae2c507`). Origen: los tres defectos de servidor que reproduce la regresión de PR #31.

| Defecto | Causa (20261215010000_reservation_transitions.sql:104-130) | Corrección |
|---|---|---|
| 1. Mesa 6 a las 14:15 aceptada con G56 a las 14:00 | La mesa suelta solo se comparaba con `r.table_id`, y el grupo solo con mesas sueltas de sus miembros. Grupo contra grupo ni se miraba. | Comparación por mesas físicas: mesa suelta o miembros del grupo, en los dos lados. |
| 2. Medianoche | Solo se miraba el mismo `date`, y `time + interval` da la vuelta a las 00:00. | Intervalos semiabiertos `date + time`, acotados a ±1 día. Candado por restaurante (misma clave que `guard_booking` de #21). |
| 3. Duración 5 / 1000 aceptada | Sin validación. | `invalid_duration` fuera de 15–720, también en altas sin mesa. |

- Migración: `supabase/migrations/20261229010000_ui_create_reservation_overlap.sql`. Es idempotente y guarda una instantánea de la definición previa. **Si detecta el modelo de #21 (trigger `guard_booking` o `reservation_internal.execute_request`), no hace nada.**
- Reversión: `supabase/rollbacks/20261229010000_ui_create_reservation_overlap.down.sql`. Restaura la definición exacta (mismo md5, ACL conservada).
- Pruebas: `supabase/tests/reservation_overlap.sql`, con 21 casos y dos restaurantes. Antes de la migración, 10 FAIL; después, 21 PASS. La salida está en `audit/lab/run-reservation-overlap.log`.
- `tenant_isolation.sql` (de #30) ahora acepta en B14, B16 y C1 los errores de los triggers de #21 (`invalid_room`, `invalid_member`, `immutable_allocation`). Con #21, el rechazo llega antes que la RLS.

Orden de fusión: #30 → esta PR. #21 puede entrar antes o después: con #21 presente, esta migración no hace nada y #21 pasa las mismas 21 pruebas; si #21 entra después, su `CREATE OR REPLACE` sustituye este RPC interino (ensayado).
