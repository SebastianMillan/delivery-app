# Eventos de pedido · EVT-01

El contrato del canal [`orders.events.v1`](../contracts/asyncapi.yaml) y sus [fixtures](../contracts/fixtures/events.json) están en BASE-03. Flyway V20 se aplica con el perfil `postgres` de BASE-02. El relay y la fábrica de listeners se habilitan con `SPRING_PROFILES_ACTIVE=postgres,events`; el outbox sigue admitiendo escrituras con solo `postgres`.

## Sandbox

Desde la raíz, `docker compose -f compose.events.yml up -d` arranca un nodo Kafka KRaft local y crea el tópico con tres particiones. `docker compose -f compose.events.yml logs kafka-topic` muestra el resultado. Kafka se anuncia en `localhost:9092`; configura `KAFKA_BOOTSTRAP_SERVERS` para otro broker. El volumen conserva el log al reiniciar. Este broker sin autenticación es solo para desarrollo local.

Fuera de local, crea el tópico y las ACL antes de arrancar la app. Cada despliegue configura sus credenciales en `spring.kafka` (p. ej., `security.protocol=SASL_SSL`, `sasl.mechanism` y `sasl.jaas.config` suministrados desde un gestor de secretos; se pueden separar en `spring.kafka.producer.properties` y `spring.kafka.consumer.properties`). El publicador necesita escritura y las autorizaciones de producción idempotente del broker; cada consumidor necesita lectura del tópico y de su propio grupo. Mantén fijo el número de particiones para no reasignar claves existentes.

## Integrar productores y consumidores

- En ORD-02, DSP-01 y MSG-03, llamar a `OrderEventOutbox.append(event)` dentro de la transacción que guarda el cambio de dominio. El dueño del pedido serializa las escrituras y asigna `eventSequence` por pedido, consecutiva desde 1; `aggregateVersion` puede repetirse. El outbox comprueba el predecesor y la unicidad, conserva el `eventId` y entrega por clave `aggregateId`. El relay espera el ACK antes de marcar. Ante un fallo, el lease caduca y el siguiente intento reenvía el mismo evento. Una caída tras el ACK puede dejar un duplicado.
- Cada proyección registra un `@KafkaListener` para `OrderEvent.TOPIC`, con `groupId` estable y `containerFactory = "orderEventListenerFactory"`. El listener pasa cada `ConsumerRecord<String, String>` a `OrderEventInbox.receive(groupId, record, effect)`, incluso los tipos sin efecto para esa proyección. `effect` solo escribe en la base dentro de la transacción del inbox. Para push y otros efectos externos se persiste un trabajo con ID estable y se ejecuta por separado.
- Un hueco deja el offset sin confirmar y detiene el avance de esa partición hasta recuperar el predecesor. Los sobres inválidos o una clave/identidad conflictiva se confirman después de guardar solo sus coordenadas Kafka y un motivo en `order_event_quarantine`. Si falta una secuencia válida, localiza el evento publicado en el outbox por pedido y secuencia y ejecuta `OrderEventInbox.replay(eventId, groupId, operatorUserId, localEffect)` desde una operación autorizada. El replay conserva identidad y orden, añade una fila de auditoría y no reemite en Kafka. Para reconstruir, usa otra proyección y otro grupo; no borres el inbox para forzar efectos existentes.
- `events.outbox.oldest.pending` mide en segundos la edad del evento sin confirmación registrada. Consulta el [runbook de outbox](../deploy/outbox-monitoring/README.md) para activar el scrape y las alertas locales. Las filas publicadas y el historial de inbox se conservan para causalidad y replay; un futuro archivado debe mantener ambas garantías.

La [bandeja MSG-01](msg-01.md) usa un grupo propio para proyectar los avisos del cliente.

## Recuperar vencimientos de cocina

Habilita el worker con `SPRING_PROFILES_ACTIVE=postgres,order-deadlines`. El perfil `events` puede habilitarse aparte para publicar en Kafka. Por defecto, el worker toma hasta 25 pedidos vencidos por ciclo y espera un segundo entre ciclos (`app.orders.deadlines.poll-delay-ms`). Cada lote se resuelve en una transacción PostgreSQL con `FOR UPDATE SKIP LOCKED`: si la aplicación se detiene antes del commit, el siguiente proceso vuelve a encontrar esos pedidos. Los plazos ya figuran en `orders.accept_by`.

El vencimiento aplica a `PENDING` con captura verificada. Al llegar a `acceptBy`, `ACCEPT` y el worker compiten por la misma fila. Si la cocina intenta aceptar tarde antes de que corra el worker, el pedido se cancela y la petición devuelve `409 order.acceptance-expired`. El cierre deja `REFUND_PENDING` en el pedido y su checkout, un `CANCEL` en el historial sin actor humano y `order.state-changed` v1 sin datos de pago ni motivo. `ACCEPT`, `REJECT`, `MARK_READY` y `CANCEL` publican el mismo tipo de evento si el pedido tiene una captura verificada. La ejecución y confirmación de la devolución son responsabilidad de PAY.

## Pruebas sobre infraestructura real

`./mvnw test` ejecuta las pruebas del sobre. Al integrar BASE-03 también comprueba sus fixtures; para pasar el archivo de otro worktree usa `-Devt01.contract.fixtures=/ruta/contracts/fixtures/events.json`.

La prueba de infraestructura usa PostgreSQL real y arranca y para su propio broker KRaft (distribución binaria de Apache Kafka 4.0.2). Usa una base PostgreSQL de pruebas con un rol que pueda crear esquemas; el esquema de prueba se crea y elimina en cada ejecución. Desde `luxurydelivery/`:

```bash
EVT01_PG_URL=jdbc:postgresql://127.0.0.1:5432/postgres \
EVT01_PG_USER=delivery EVT01_PG_PASSWORD='...' \
EVT01_KAFKA_HOME=/ruta/kafka_2.13-4.0.2 \
./mvnw -Dtest=OrderEventInfrastructureTests test
```

La prueba de infraestructura aísla el relay con una escritura de dominio sintética: comprueba rollback y persistencia sin broker, reanudación tras reinicio, fallo posterior al ACK, orden, duplicado, huecos, cuarentena y replay. `PostgresCheckoutTests` también verifica el vencimiento real y su publicación por Kafka. Para ejecutarla, usa `-Dord01.postgres.tests=true`, `DB_URL`/`DB_USER`/`DB_PASSWORD` de PostGIS y `EVT01_KAFKA_HOME`. Si ejecutas también la restauración legada, `BASE02_TEST_DB_URL` debe apuntar a otra base vacía.
