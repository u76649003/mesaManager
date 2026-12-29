# #28 · Reservas y sincronización Android-web: evidencia

Solo datos ficticios (`*@example.test`, «Restaurante Ficticio», «Sala QA», mesas 1–8).
Solo Supabase local: Postgres `supabase/postgres:17.6.1.139` y PostgREST v14.13 en
127.0.0.1:2811/2812, GoTrue v2.191.0 para iniciar sesión en la web. No se ha tocado
ninguna base remota ni se ha aplicado ninguna migración nueva.

## Pruebas

| Prueba | Comando | Resultado |
| --- | --- | --- |
| Unitarias web (lógica de clave, reintentos, 409, grupos) | `npm run test:reservations` | 15/15 |
| Unitarias Android (misma lógica en Kotlin) | `./gradlew :app:testDirectDebugUnitTest` | 54/54 (13 nuevas) |
| Regresión cruzada contra PostgREST local | `npx tsx --test scripts/qa/reservations-sync-28.test.mts` | 9 superadas, 3 `todo` (servidor) |
| App web real (Next dev contra el stack local) | navegador de Orca, móvil 390×844 y tablet 820×1180 | ver capturas |
| TypeScript | `npx tsc --noEmit` | sin errores |

## Estado por caso (QA)

| Caso | Estado | Evidencia |
| --- | --- | --- |
| Altas simultáneas web + Android, misma mesa | APROBADA | regresión: 1 creada, 1 `table_conflict`, 1 fila |
| Respuesta perdida tras crear (con mesa y sin mesa) | APROBADA | regresión + `tablet-1-respuesta-perdida.png` (1 POST, 1 fila, aviso «no se ha duplicado») |
| Sin conexión y vuelta, misma clave | APROBADA | regresión: 3 intentos con la misma `request_id`, 1 fila |
| Misma clave con otro cuerpo → 409 | APROBADA (cliente) | regresión: `key_reused`, sin segunda fila. El servidor actual no guarda claves; ver cambio SQL |
| Cambio de grupos: reutilizar grupo existente | APROBADA | `movil-1-alta-grupo.png`: alta con «Mesas 5 y 6», siguen 2 grupos |
| Editar grupo sin borrar asignaciones de otras reservas | APROBADA (revisión de código) | el grupo antiguo solo se borra si ninguna otra reserva lo usa |
| Cancelar y volver a reservar la franja | APROBADA | regresión; una cancelada nunca cuenta como «ya creada» |
| Edición web (PATCH directo, contrato actual) | APROBADA | regresión |
| Duración 15–720 en clientes | APROBADA | unitarias web y Android |
| Mesa suelta frente a reserva de grupo (G56 14:00 + mesa 6 14:15) | FALLIDA (servidor) | el RPC acepta la mesa 6. La web lo evita en el cliente; Android no. Ver cambio SQL |
| Medianoche (23:00 + 90 min frente a 23:30) | FALLIDA (servidor) | `time + interval` da la vuelta a las 00:00 |
| Duración fuera de 15–720 en servidor | FALLIDA (servidor) | el RPC acepta 5 y 1000 |
| Capacidad histórica | PENDIENTE | depende del modelo de compromisos de #21 / #25 |
| Capturas Android en dispositivo | PENDIENTE | el único emulador activo es de otro trabajo; no se ha sobrescrito su app |

## Cambio SQL propuesto (no aplicado; lo coordina #25)

1. **Claves de idempotencia en `ui_create_reservation`** (mismo contrato que #21):
   tabla interna `(tenant, actor, request_id) → (fingerprint, reservation_id)`. La misma
   clave con el mismo cuerpo devuelve la reserva existente; con otro cuerpo,
   `RAISE ... USING ERRCODE = 'PT409'` (HTTP 409, mensaje `key_reused`). Los clientes ya
   envían `request_id` y entienden el 409.
2. **Solape mesa suelta frente a grupo**: al reservar `table_id`, rechazar también si hay
   una reserva activa con `group_id` cuyo grupo contiene esa mesa. Al reservar un grupo,
   comprobar también reservas de otros grupos que comparten mesas.
3. **Medianoche**: comparar con `timestamp` (`date + time`) e incluir reservas del día
   anterior que acaban después de las 00:00, y tomar el lock de los dos días afectados.
4. **Duración**: `CHECK (duration_minutes BETWEEN 15 AND 720)` o validación en el RPC.
