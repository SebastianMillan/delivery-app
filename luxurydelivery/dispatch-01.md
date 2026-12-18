# DSP-01 · Disponibilidad y ofertas en PostgreSQL

Las rutas de ofertas están activas con `SPRING_PROFILES_ACTIVE=postgres,dispatch` y usan el Bearer de Spring. Flyway aplica `V90` en el perfil `postgres`. Activar `dispatch` en H2 no registra estas rutas ni su tarea de caducidad.

| Operación | Permiso efectivo | Comportamiento |
| --- | --- | --- |
| `PUT /api/v1/rider/availability?restaurantId=…` | Global `rider:operate` | Selecciona una sede activa para el turno de la propia cuenta. Sin parámetro conserva la sede anterior o elige la única sede activa. Si no puede determinarla al activar, devuelve `422 dispatch.site-required`. Al salir de turno o cambiar de sede se cierran las ofertas anteriores. |
| `GET /api/v1/dispatch/restaurants/{restaurantId}/eligible-riders` | `dispatch:write` de la sede solicitada | Lista paginada de referencias `riderId` en turno, con capacidad y permiso global efectivo. Una sede fuera de ámbito, inactiva, técnica o inexistente devuelve `404`. |
| `POST /api/v1/orders/{orderId}/offers` | `dispatch:write` de la sede del pedido | Emite una oferta para un rider con permiso activo, disponible en esa sede y sin encargo activo. El pedido debe estar en `IN_KITCHEN` o `READY`, sin encargo ni incidencia abierta. Comprueba la versión del pedido y recupera la misma oferta al reintentar el mismo comando. |
| `GET /api/v1/orders/{orderId}/offers` | `dispatch:write` de la sede del pedido | Historial paginado. Una oferta vencida ya aparece como `EXPIRED` aunque aún no haya pasado la tarea de caducidad. |
| `GET /api/v1/rider/offers` | Global `rider:operate` | Ofertas propias vigentes, con las referencias del pedido, del rider y de la sede; también estado, versión y caducidad. No incluye dirección, teléfono ni GPS. |
| `POST /api/v1/rider/offers/{offerId}/actions` | Global `rider:operate` y titularidad de la oferta | `DECLINE` rechaza la oferta. `ACCEPT` asigna y reconoce el pedido; uno solo gana. Repetir el mismo comando devuelve la misma respuesta, incluso tras liberar la asignación. Una oferta vencida o invalidada devuelve `409 dispatch.offer-closed`. |

El permiso global de rider permite elegir la sede del turno y no concede acceso a despacho. La elegibilidad del corte usa la sede como ámbito; no hay filtros por zona geográfica. PostgreSQL fija un TTL de dos minutos y verifica el vencimiento incluso cuando una petición esperó un bloqueo. La tarea de caducidad persiste las ofertas vencidas en lotes de 200 con `SKIP LOCKED`; no depende de temporizadores en memoria para recuperar el trabajo tras otro arranque.

## Asignación y liberación

`OrderAssignmentPort.accept(AcceptOffer)` recibe `orderId`, `restaurantId`, `riderId`, `offerId`, `assignmentId`, `requestId`, `expectedOfferVersion` y `expectedOrderVersion`. DSP conserva el comando original del rider y toma la versión del pedido después de bloquearlo: un paso de cocina a `READY` no obliga a reemitir una oferta vigente.

- DSP bloquea identidad del rider y luego pedido, comprueba turno, capacidad, permisos y vigencia de la oferta, y reserva en `dispatch_offer`. `OrderService` participa en la misma transacción (`MANDATORY`): valida la sede activa, la identidad `Rider`, la versión actual y `IN_KITCHEN`/`READY`, y guarda rider, reconocimiento y auditoría `ASSIGN` con el actor y `requestId`. Si falla algo, también se deshace la reserva.
- La oferta ganadora y el cierre de las competidoras se confirman juntos. El outbox registra `dispatch.assignment-accepted` v1 con clave `orderId`, versión posterior a asignar y el `requestId` como correlación. El payload contiene solo `assignmentId`. Los pedidos históricos sin eventos empiezan su secuencia en 1.
- Con `postgres,dispatch`, un `ASSIGN` legado nuevo devuelve `409 order.assignment-via-dispatch`. Actualiza todas las réplicas que escriben pedidos antes de activar el perfil: los binarios anteriores no consultan las reservas de V90. Sin `dispatch`, PostgreSQL conserva el flujo legado y protege las reservas ya activas. La demo H2 conserva su flujo de asignar y reconocer por separado.
- El `UNASSIGN` legado sigue reservado a administración y solo antes de recoger. Desasignar o cerrar desde cualquier ruta ya autorizada marca `released_at` e invalida las ofertas pendientes del pedido, en la misma transacción. La liberación solo toma el bloqueo del pedido; no intenta adquirir después el de un rider. El historial de la oferta aceptada conserva `assignmentId`; tras desasignar, el rider anterior deja de ver el pedido.

La reasignación operativa se hace liberando primero y emitiendo una oferta nueva con la versión del pedido resultante. [DSP-02 H1](dispatch-02.md) activa la consulta de asignaciones propias, la recogida y la entrega con PIN en un perfil adicional. Quedan pendientes el comando v1 de desasignación por sede y las colas.

## Reproducir

Con Java 21 y binarios locales de PostgreSQL/PostGIS, ejecuta desde la raíz:

```bash
bash luxurydelivery/scripts/test-dispatch-postgres.sh
```

El script crea un clúster nuevo con credenciales aleatorias y escucha solo en `127.0.0.1`. `PGBIN` permite señalar los binarios y `DSP_TEST_PG_PORT` cambiar el puerto por defecto (`55491`). Al salir detiene el clúster y conserva los logs en el directorio temporal indicado. Los informes Surefire quedan en `luxurydelivery/target/surefire-reports/`.

La suite activa `postgres,dispatch` e invoca ORD y DSP a través de HTTP. Comprueba los bloqueos reales para dos riders por pedido, dos pedidos por rider y ofertas contra `ASSIGN` legado. Prueba también el rollback tras escribir en el outbox, la caducidad tras reiniciar, los permisos, la reasignación y la liberación al cerrar. Con `EVT01_KAFKA_HOME` apuntando a una distribución Kafka local, la suite comprueba la publicación del evento de asignación después de los de creación y cocina. Para ejecutar la suite general con restauración, `BASE02_TEST_DB_URL` debe apuntar a una base distinta de `DB_URL`.
