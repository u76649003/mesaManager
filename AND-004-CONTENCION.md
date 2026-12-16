# AND-004 · Propuesta de contención y conciliación

**Pendiente de aprobación del titular. No ejecutada en producción.** El despliegue de la PR 13 podía emitir más de una sesión por reserva. Esto establece exposición al riesgo. Para determinar si hubo pagos duplicados hay que contrastar los registros de Stripe y de reservas.

## 1. Detener la emisión

1. El titular designa responsable, intervalo de revisión y cuentas afectadas. Registrar en UTC el inicio del primer despliegue afectado y el momento del corte. Incluir las sesiones todavía abiertas de versiones anteriores.
2. Con autorización, suspender la creación de anticipos online en todos los emisores y versiones, incluidas las acciones de servidor invocadas por voz, dominios antiguos y vistas previas con claves reales. Pausar el envío de enlaces y la cancelación de reservas con anticipo. Mantener activos los webhooks, retornos y cobros de suscripciones. Si el proveedor de alojamiento no permite aislar las acciones, aprobar primero una versión de contención que deniegue crear sesiones. Ocultar un botón deja operativos los enlaces compartidos.
3. Esperar a que terminen las peticiones en curso y verificar en los registros de cada cuenta que ya no se crean sesiones de anticipo. No usar pagos reales para probar el bloqueo. Mantener la pausa ante cualquier emisor sin identificar.

## 2. Inventario por cuenta

El titular debe confirmar el mapa de restaurantes y cuentas actuales y anteriores, incluidas las que usaron la clave global. Verificar el identificador de cuenta de cada clave y separar pruebas y producción. No copiar claves ni información de clientes al informe.

En cada cuenta, consultar todas las páginas de [Checkout Sessions](https://docs.stripe.com/api/checkout/sessions/list) en modo de solo lectura y cruzarlas con las reservas, incluidas canceladas y eliminadas. Agrupar por restaurante y metadata.reservationId entre todas las cuentas. Conservar en un registro restringido el ID de cuenta, reserva, sesión, PaymentIntent, moneda, importe, estado, fechas y resultado. Separar las suscripciones. Investigar referencias ausentes o inválidas, sin asignar por nombre o por importe. Contrastar los pagos con devoluciones y disputas en Stripe.

| Situación | Actuación propuesta bajo aprobación |
|---|---|
| Una o más sesiones abiertas | Cerrar **todas** las sesiones de anticipo afectadas con [Expire Checkout Session](https://docs.stripe.com/api/checkout/sessions/expire). Recuperar cada sesión y verificar su estado final. Si falla el cierre, repetir la lectura porque el pago pudo ganar la carrera. |
| Sesión expirada | Confirmar que no hay cobro, enlace de recuperación activo ni sesión derivada pendiente. |
| Completada y sin pago definitivo | Mantener el bloqueo hasta el evento asíncrono y la consulta del PaymentIntent. Un fallo definitivo requiere revisión antes de reabrir el anticipo. |
| Un pago confirmado | Verificar cuenta, reserva, importe y EUR. Reprocesar el evento firmado en el destino correcto tras comprobar la migración. Contrastar la única confirmación. Si ya constaba pagada, vincular el identificador sin repetir recibo. |
| Varios pagos, importe distinto, reserva cancelada o ausente, cuenta histórica o firma sin verificar | Mantener el bloqueo. Conservar todos los identificadores, contrastar cada PaymentIntent y elevar al titular. Cualquier devolución, reasignación o contacto con clientes requiere decisión explícita y registro independiente. |

Repetir el inventario tras el cierre de sesiones y cotejarlo con los eventos de Workbench. Una página incompleta, una cuenta inaccesible o una liquidación pendiente impiden declarar conciliado el grupo. El procedimiento no autoriza reembolsos, cambios de términos ni modificaciones de cuentas.

## 3. Activación y reversión propuestas

1. Con la emisión todavía suspendida, comprobar copia de seguridad y aplicar la migración de la PR en el entorno autorizado. Validar las políticas y los destinos firmados antes de activar la emisión. Mantener los eventos de suscripción en el destino global.
2. Configurar los identificadores de cuenta por restaurante según AND-004.md. Dejar fuera del mapa los restaurantes pendientes. Las claves de cuentas anteriores se usan para la consulta y el cierre autorizado de sesiones. Sus cobros requieren conciliación independiente antes de la activación.
3. Validar primero en sandbox la matriz de QA. Exigir aprobación separada para producción. Revisar los registros de conciliación, estados de webhooks y sesiones tras la activación. Ante discrepancias, detener otra vez la emisión, conservar registros y mantener el procesamiento de eventos. Evitar volver a una versión que emita sesiones sin control.
