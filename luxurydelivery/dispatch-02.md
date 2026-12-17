# DSP-02 H1 · Recogida y entrega con PIN

El corte usa las ofertas de [DSP-01](dispatch-01.md) y el escritor de pedidos de ORD. Actívalo en el sandbox PostgreSQL/PostGIS con Java 21 y la configuración local de base y autenticación:

```bash
export SPRING_PROFILES_ACTIVE=postgres,dispatch,delivery-proof
export APP_DISPATCH_PIN_SECRET="$(openssl rand -base64 32)"
./mvnw spring-boot:run
```

Ejecuta el comando desde `luxurydelivery/`. Guarda el secreto en la configuración privada del sandbox y conserva el mismo valor tras reiniciar y en todas las réplicas. El arranque del perfil exige al menos 32 bytes en Base64. Cambiarlo invalida los PIN en tránsito y la comprobación de reintentos de entrega con el código anterior. Antes de activar el perfil, termina los encargos DSP-01 ya recogidos por la ruta legada: esa recogida histórica no tiene una prueba H1. Actualiza y configura todas las réplicas escritoras con el mismo perfil.

## Probar el recorrido

1. Con las rutas de DSP-01, activa el turno del rider, emite una oferta en su sede y acéptala. Lleva el pedido a `READY` desde cocina.
2. Con la sesión del rider, consulta `GET /api/v1/rider/assignment` o `GET /api/v1/assignments/{assignmentId}`. Envía `PICK_UP` a `POST /api/v1/assignments/{assignmentId}/actions` con `expectedVersion: 0` y un `requestId` nuevo.
3. Con la sesión del cliente propietario, usa `GET /api/v1/orders/{orderId}/delivery-pin` mientras el pedido está en ruta. La respuesta privada lleva `Cache-Control: no-store`. En el sandbox, pasa el código al rider por el mismo medio que usaría el destinatario. No lo incluyas en URLs ni guardes el cuerpo de la respuesta en un log.
4. Con la sesión del mismo rider, envía `DELIVER` con `expectedVersion: 1`, un `requestId` nuevo y `"pin"` como cadena de seis dígitos. La respuesta indica `COMPLETED`, `DELIVERED` y versión `2`. Tras perder una respuesta, reenvía exactamente el mismo comando o consulta la asignación por su ID. La consulta del encargo activo devuelve `204` tras entregar.

La ventana empieza al recoger y dura treinta minutos. Solo el cliente propietario recupera el PIN activo y consultarlo no renueva el plazo. PIN incorrecto y caducado devuelven respectivamente `422 delivery.pin-invalid` y `422 delivery.pin-expired`. Tras tres comandos fallidos distintos, otro intento devuelve `429 delivery.pin-attempts-exhausted`, incluso con el PIN correcto. El reintento del mismo fallo devuelve el rechazo original mientras la entrega sigue en curso y no comprueba otro PIN. Una asignación revocada devuelve `404`, incluso al mismo rider si después se le vuelve a asignar el pedido.

Flyway aplica V105 después de V100. V105 guarda el plazo, las claves de comandos y el instante de consumo ligados a la asignación de V90. El PIN se deriva mediante HMAC del identificador de asignación y del secreto; no se guarda en PostgreSQL. Ni las vistas del rider, ni la auditoría, ni el outbox contienen el PIN. El rider recibe el destino solo durante el trayecto y el historial completado omite ambas direcciones. Si no existen datos estructurados concordantes de la sede, se omite la dirección de recogida.

La recogida abre la prueba y la entrega consume el PIN, libera la reserva y publica `order.state-changed` v1 en la misma transacción del pedido. Las rutas legadas de recogida y entrega rechazan un encargo protegido con `409 order.delivery-via-assignment`. Apagar el perfil no permite saltarse una prueba ya abierta. El flujo legado sin reserva DSP y la demo H2 siguen disponibles. Las rutas v1 de soporte, incidencias, excepciones y desasignación por sede quedan fuera de H1.

## Pruebas automatizadas

Desde la raíz del repositorio:

```bash
export EVT01_KAFKA_HOME=/ruta/a/la/distribucion/local/de/kafka
bash luxurydelivery/scripts/test-dispatch-postgres.sh
```

`EVT01_KAFKA_HOME` activa la prueba con broker Kafka real. Para la suite general, `BASE02_TEST_DB_URL` debe apuntar a una base separada de `DB_URL`. La clase H1 usa el mismo flag `dsp01.postgres.tests` que DSP-01 y configura un secreto efímero propio, sin imprimirlo.
