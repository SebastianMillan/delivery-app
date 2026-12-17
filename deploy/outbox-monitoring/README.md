# Runbook · Outbox de pedidos

## Activar y comprobar

1. Prepara [PostgreSQL](../README.md#ensayo-persistente-tras-base-01-y-base-02) y [Kafka](../../luxurydelivery/README.events.md#sandbox) locales. Arranca la API con `SPRING_PROFILES_ACTIVE=postgres,events,outbox-metrics`. Sin `outbox-metrics` el exportador está desactivado. El perfil abre `127.0.0.1:9091` solo para `/actuator/prometheus`, con métricas de outbox sin etiquetas por pedido o evento. Ejecuta Prometheus en el mismo host (en el mismo espacio de red si la API corre en contenedor). No publiques ese puerto ni lo añadas al proxy de la API.
2. Desde este directorio, valida las reglas y arranca Prometheus en loopback:

   ```bash
   promtool check config prometheus.yml
   promtool test rules outbox.test.yml
   prometheus --config.file=prometheus.yml --web.listen-address=127.0.0.1:9090 \
     --storage.tsdb.path="$(mktemp -d)"
   ```

3. Comprueba en `http://127.0.0.1:9090/targets` que `delivery-outbox` está `UP`. El scrape directo con `curl -fsS http://127.0.0.1:9091/actuator/prometheus` debe mostrar `events_outbox_oldest_pending_seconds` y `events_outbox_publish_failures_total`. Por el puerto de API (o `/api/actuator/prometheus` vía panel) el scrape debe ser rechazado. Las sondas BASE-04 siguen en `/healthz/live` (proceso) y `/healthz/ready` (JDBC): Kafka caído no hace fallar readiness.

## Diagnosticar y recuperar

| Aviso | Cuándo se activa | Primera comprobación |
| --- | --- | --- |
| `DeliveryOutboxLag` | El evento sin confirmar más antiguo supera 60 s durante 1 min. | Verifica que `events` está activo, que el relay sigue sondeando y que puede publicar en `orders.events.v1`. |
| `DeliveryOutboxPublishFailure` | Aumentan los intentos fallidos en una ventana de 5 min. | Busca el aviso `Order event relay will retry` en los logs de esa instancia. Comprueba disponibilidad, ACL y conectividad de Kafka; si falla JDBC, verifica PostgreSQL y el estado de la migración. |

Si `up{job="delivery-outbox"}` es `0`, corrige primero el scrape. Si está `UP` pero faltan las series o el lag es `NaN`, revisa los perfiles, la consulta del gauge y `/healthz/ready`; ausencia de datos no demuestra que la cola esté vacía. Los umbrales son iniciales y se ajustan con QA-02; los avisos se ven en `/alerts` de este Prometheus local.

Restaura la dependencia o la configuración que falló. El relay reintenta automáticamente al vencer el lease (30 s); deja que drene antes de plantear un replay. No borres filas ni reinicies offsets. Si llegó el ACK pero no se pudo registrar en PostgreSQL, Kafka puede recibir el mismo evento otra vez; el inbox deduplica. Si el lag no baja tras recuperar dependencias, escala con los logs del relay y el procedimiento de [huecos/replay de EVT-01](../../luxurydelivery/README.events.md#integrar-productores-y-consumidores).

Cierra al confirmar que el lag vuelve a `0`, el contador deja de aumentar y la proyección vuelve a avanzar. El aviso de fallo puede seguir activo hasta que el último aumento salga de la ventana de 5 min. Registra hora de aviso, recuperación de la dependencia, drenaje y resultado, sin payloads, secretos ni datos de pedido.

## Ensayo reproducible

Ejecuta [`OrderEventInfrastructureTests`](../../luxurydelivery/README.events.md#pruebas-sobre-infraestructura-real) con PostgreSQL 18.7 y Kafka KRaft 4.0.2. La prueba detiene el broker, mantiene la escritura y comprueba el scrape con dos eventos pendientes y un fallo. Al reiniciar Kafka también fuerza un fallo al marcar un ACK en PostgreSQL. Verifica drenaje, lag `0`, contador en `2` y efectos aplicados una sola vez. La línea `Outbox drill` deja los tiempos locales; la prueba adelanta el vencimiento de los leases para no esperar a que caduquen.

Resultado local del 17-12-2026: el lag observado durante la caída fue de 5,437 s. Los dos eventos pendientes se drenaron en 24,554 s desde la parada del broker y en 686 ms desde que volvió a responder, con los leases adelantados por la prueba. Prometheus 3.12.0 confirmó el scrape `UP`; `promtool` verificó la activación y la resolución de ambos avisos.
