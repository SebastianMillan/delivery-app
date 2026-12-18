# MSG-01 · Bandeja de avisos de pedido

`GET /api/v1/notifications` lista los avisos de los pedidos activos del cliente autenticado. Cada aviso trae `eventId`, `orderId` (cadena), `state` y `occurredAt`. La respuesta lleva `Cache-Control: no-store`; una cuenta cliente sin avisos recibe `200` con `items: []`. Usa `page` (desde `0`) y `size` (20 por defecto, máximo 100). La primera página empieza por el evento más reciente; en caso de empate, se ordena por `eventId` descendente.

## Activación y permisos

- Usa PostgreSQL/PostGIS y `SPRING_PROFILES_ACTIVE=postgres,notifications`. Flyway crea `delivery.customer_order_notice` con V100. El endpoint sigue disponible con el broker caído.
- Para recibir nuevos avisos, añade `events` a los perfiles y configura `KAFKA_BOOTSTRAP_SERVERS` según [EVT-01](README.events.md). Las instancias comparten el grupo estable `customer-order-notices-v1`. La credencial del consumidor requiere `READ` sobre `orders.events.v1` y sobre su grupo; el relay conserva sus permisos de publicación.
- V100 necesita permisos de migración. Con el datasource de la aplicación, la proyección consulta `orders`, comprueba `order_event_inbox` e inserta en `order_event_inbox`, `order_event_quarantine` o `customer_order_notice`. La API lee `customer_order_notice` y `orders`, además de las consultas de autenticación y alcance vigentes.
- La ruta requiere el Bearer legado de Spring y una cuenta activa con rol efectivo `CLIENT`. Los permisos de sede, soporte, plataforma y reparto no dan acceso. El titular se obtiene de la sesión; no hay un filtro de cuenta en el contrato. La consulta comprueba que el cliente sigue siendo titular y que el pedido sigue activo. Una sesión ausente o inválida recibe `401`; otro rol recibe `403`.

## Primer corte

El listener pasa todos los sobres al `OrderEventInbox`: los tipos sin aviso avanzan la secuencia, los duplicados se descartan y los huecos bloquean la partición hasta recuperar el predecesor mediante el procedimiento de EVT-01. Solo `order.created` y `order.state-changed` generan avisos. El titular se resuelve en `orders.client_id` al proyectar. Si no hay pedido local con titular, se registra el evento en el inbox sin crear aviso. La inserción y su marca del inbox comparten transacción; la clave `(client_id, event_id)` protege el efecto. El payload Kafka conserva el esquema cerrado v1, sin identidad del cliente, texto, destino ni datos de pago.

La primera activación consume los eventos que aún estén retenidos. Para un pedido con una secuencia inicial ausente se necesita recuperar los eventos previos; la bandeja no reconstruye avisos a partir del estado actual. La recuperación de eventos publicados conserva la auditoría de EVT-01 usando `OrderNoticeService::project` como efecto local.

La [bandeja del cliente](../luxurydelivery-customer-app/README.md#consultar-avisos-de-pedidos-cli-03-opt-in) consume esta API en `checkout-v1`. Quedan pendientes los avisos específicos de retraso, asignación y reembolso, la retención y los avisos para otros actores. Registro de instalaciones, FCM/APNs, reintentos y revocación quedan para otro corte.

## Prueba local

Desde `luxurydelivery/`, con `DB_URL`, `DB_USER` y `DB_PASSWORD` de una base PostGIS desechable:

```bash
./mvnw -Dmsg01.postgres.tests=true -Dtest=PostgresOrderNoticeTests test
```

La prueba alimenta el inbox con las [fixtures de eventos](../contracts/fixtures/events.json) y compara las dos páginas HTTP. Comprueba aislamiento entre clientes, bajas, secuencia faltante, cuarentena, duplicados y rollback. Si exportas `EVT01_KAFKA_HOME` con Kafka 4.0.2, la suite además arranca un broker KRaft temporal y prueba el listener con entregas duplicadas.
