# AND-006 · Reservas y reintentos

Rama apilada sobre la PR 19. Probar en una base local desechable con datos ficticios. No aplicar a una base compartida.

## Contrato

- La migración 20261218000000 guarda assigned_tables y assigned_capacity. Para las filas previas reconstruye la asignación desde el plano disponible, sin poder recuperar distribuciones históricas. Una mesa sin tipo o ajena no aporta capacidad válida. Revisar filas asignadas sin capacidad y solapes preexistentes antes de plantear un despliegue. El backfill actualiza updated_at.
- Las altas usan la capacidad actual. Un cambio de personas no puede superar ni la capacidad asignada ni la vigente. No hay límite de mesa si no hay asignación. La duración admitida es de 15 a 720 minutos inclusive. Intervalos locales semiabiertos, incluso al cruzar medianoche. Cancelled, no_show y completed liberan.
- Una ampliación segura afecta a reservas nuevas. Las anteriores conservan sus mesas. Se bloquea retirar una mesa comprometida o incorporar una que ya tenga otra reserva solapada. Seleccionar un grupo en web o Android envía expected_table_ids. Si el grupo cambia antes de guardar se devuelve 409 allocation_changed. La reserva y la composición se serializan por restaurante bajo READ COMMITTED. Un interbloqueo requiere reintentar la transacción completa con la misma clave.
- ui_create_reservation y assistant_execute_reservation admiten request_id UUID dentro del JSON de alta. Hay una clave por usuario, restaurante e intención. Repetir el mismo cuerpo devuelve el mismo identificador, reutilizar la clave con otro cuerpo o vía da 409 key_reused. Si la fila se borró, 410. Se mantiene la firma para clientes antiguos sin clave, que aún pueden duplicar altas sin mesa. La tabla privada guarda huella e identificador sin caducidad. Definir retención antes de producción.
- Los clientes persisten la clave antes del envío y la eliminan al confirmar. Un cuerpo idéntico pendiente dentro del mismo perfil y flujo se trata como reintento hasta confirmar. Sincronizar dos dispositivos o recuperar una clave tras borrar almacenamiento queda fuera. La protección cubre la fila de reserva, no envíos de correo ni cobros.
- ui_update_party_size(p_id, p_size, p_seen) exige owner activo, mismo restaurante y pending o confirmed. Conservar updated_at completo. Una versión obsoleta devuelve 409. No se concede UPDATE. El modal web se limita a personas y cancelación. Las transiciones de sala se aplican en servidor sobre las mesas almacenadas.

## QA local

1. Ejecutar las migraciones en orden y los scripts SQL service_read, table_status, web_form_read, ui_settings y commitments de supabase/tests. Cada prueba revierte sus fixtures. Comprobar que PATCH sigue dando 403.
2. En dos sesiones reservar un grupo 5+6 a las 23:30 y la mesa 6 a las 00:15 del día siguiente en ambos órdenes. Solo una alta debe confirmar. Con una reserva en 7 solapada, añadirla al grupo debe fallar. Repetir retirada de 6 y sustitución. Confirmar que añadir una mesa libre conserva las dos mesas originales al sentar y completar.
3. En Android Direct, web y voz probar 14, 15, 720 y 721 minutos. Reducir plazas tras seleccionar una mesa y antes de enviar. Debe rechazarse el exceso. Editar SinMesa de tres personas a dos y recargar. Comprobar que sigue sin mesa, con mismo ID y duración. Intentar cambiarla con otro restaurante, perfil inactivo y versión anterior.
4. Perder la respuesta de un alta, reabrir el cliente y repetir los mismos datos. Comprobar un ID. Tras éxito, una nueva intención idéntica sin mesa debe crear otro ID. Repetir con dos sesiones, cambiando también los datos con igual clave y revirtiendo la primera transacción.
5. Validar TypeScript con npx tsc --noEmit y Android desde android-native con gradlew.bat -Pllama.abis=arm64-v8a :app:testDirectDebugUnitTest :app:assembleDirectDebug. Usar solo URL y clave del entorno local de pruebas. Para conexión USB ver AND006-QA.md.
