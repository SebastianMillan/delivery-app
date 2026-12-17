# DSP-01 · Disponibilidad y ofertas en PostgreSQL

Las rutas de ofertas están activas con `SPRING_PROFILES_ACTIVE=postgres,dispatch` y usan el Bearer de Spring. Flyway aplica `V90` en el perfil `postgres`. Activar `dispatch` en H2 no registra estas rutas ni su tarea de caducidad.

| Operación | Permiso efectivo | Comportamiento |
| --- | --- | --- |
| `PUT /api/v1/rider/availability?restaurantId=…` | Global `rider:operate` | Selecciona una sede activa para el turno de la propia cuenta. Sin parámetro conserva la sede anterior o elige la única sede activa. Si no puede determinarla al activar, devuelve `422 dispatch.site-required`. Al salir de turno o cambiar de sede se cierran las ofertas anteriores. |
| `POST /api/v1/orders/{orderId}/offers` | `dispatch:write` de la sede del pedido | Emite una oferta para un rider con permiso activo, disponible en esa sede y sin encargo activo. El pedido debe estar en `IN_KITCHEN` o `READY`, sin encargo ni incidencia abierta. Comprueba la versión del pedido y recupera la misma oferta al reintentar el mismo comando. |
| `GET /api/v1/orders/{orderId}/offers` | `dispatch:write` de la sede del pedido | Historial paginado. Una oferta vencida ya aparece como `EXPIRED` aunque aún no haya pasado la tarea de caducidad. |
| `GET /api/v1/rider/offers` | Global `rider:operate` | Ofertas propias vigentes, con las referencias del pedido, del rider y de la sede; también estado, versión y caducidad. No incluye dirección, teléfono ni GPS. |
| `POST /api/v1/rider/offers/{offerId}/actions` | Global `rider:operate` y titularidad de la oferta | Admite `DECLINE` y permite reintentar el mismo comando. `ACCEPT` devuelve `503 dispatch.assignment-unavailable` mientras falte el puerto de ORD-02; la oferta no cambia. |

El permiso global de rider permite elegir la sede del turno y no concede acceso a despacho. La elegibilidad del corte usa la sede como ámbito; no hay filtros por zona geográfica. PostgreSQL fija un TTL de dos minutos y verifica el vencimiento incluso cuando una petición esperó un bloqueo. La tarea de caducidad persiste las ofertas vencidas en lotes de 200 con `SKIP LOCKED`; no depende de temporizadores en memoria para recuperar el trabajo tras otro arranque.

## Firma para integrar con ORD-02

`OrderAssignmentPort.accept(AcceptOffer)` recibe `orderId`, `restaurantId`, `riderId`, `offerId`, `assignmentId`, `requestId`, `expectedOfferVersion` y `expectedOrderVersion`. DSP conserva el comando original del rider y toma la versión del pedido después de bloquearlo: un paso de cocina a `READY` no obliga a reemitir una oferta vigente.

- El adaptador de ORD-02 debe participar en la **misma transacción PostgreSQL** (propagación `MANDATORY`), sin llamadas de red. ORD-02 confirma la sede, representación del rider, versión y transición del pedido, y persiste el cambio y su evento. Rechaza una transición inválida con una excepción que revierte la transacción completa. DSP comprueba el permiso y el turno del rider, y conserva la oferta, el identificador de asignación y el resultado del comando.
- DSP bloquea la identidad del rider y el pedido en ese orden antes de reservar. Los índices parciales de `V90` impiden dos reservas activas por pedido o rider, y la oferta ganadora se confirma junto con el cierre de las competidoras. El historial conserva el `assignmentId` al liberar el encargo mediante `released_at`.
- Para habilitar la aceptación real, ORD-02 debe migrar `ASSIGN`, `UNASSIGN` y `ACKNOWLEDGE_ASSIGNMENT` al mismo flujo de asignación y conservar una sola escritura de pedidos. Acordar también los comandos de liberación (cierre o desasignación autorizada antes de recoger) en la misma transacción; este corte no los expone. Quedan pendientes reasignación supervisada, colas, eventos de despacho e integración con el panel y la app de rider.

## Reproducir

Con Java 21 y binarios locales de PostgreSQL/PostGIS, ejecuta desde la raíz:

```bash
bash luxurydelivery/scripts/test-dispatch-postgres.sh
```

El script crea un clúster nuevo con credenciales aleatorias y escucha solo en `127.0.0.1`. `PGBIN` permite señalar los binarios y `DSP_TEST_PG_PORT` cambiar el puerto por defecto (`55491`). Al salir detiene el clúster y conserva los logs en el directorio temporal indicado. Los informes Surefire quedan en `luxurydelivery/target/surefire-reports/`.

La suite comprueba que PostgreSQL bloquea de verdad a la segunda petición en las dos carreras: dos riders por un pedido y un rider por dos pedidos. El puerto doble verifica que ve la reserva en la transacción activa y puede forzar rollback. Otro arranque, sobre la misma base y sin ese doble, recupera la caducidad pendiente y confirma el `503` de aceptación. Las peticiones de prueba pasan por seguridad y los controladores HTTP.

Resultado local sobre `d65ff25`: 6 pruebas DSP en PostgreSQL 18.7/PostGIS, sin fallos ni omisiones, con migración limpia hasta `V90` y reapertura de la misma base. `./mvnw test`: 132 aprobadas y 66 omitidas por perfiles opt-in. `contracts`: 5 pruebas, tipos generados verificados y sin cambios incompatibles frente a `d65ff25`. El consumidor Ionic de reparto compiló y pasó sus 16 pruebas con los tipos nuevos.
