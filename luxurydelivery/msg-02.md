# MSG-02 · Invalidación de pedidos del panel

El panel puede escuchar `GET /api/auth/session/order-updates/{restaurantId}` detrás de su proxy. Spring recibe la ruta sin `/api`. La fuente de verdad sigue siendo `GET /api/v1/orders` (lista y detalle, con la autenticación y vista REST que corresponda). La señal solo indica que hay que volver a leer.

## Activación y contrato

- Arrancar las réplicas con `SPRING_PROFILES_ACTIVE=postgres,events,order-updates`, conectadas a la misma base PostgreSQL/PostGIS y al mismo Kafka. Flyway V110 añade `delivery.order_update_cursor`. El grupo `operations-order-updates-v1` requiere lectura de `orders.events.v1`; cada réplica sirve SSE leyendo el cursor compartido, sin afinidad en el proxy.
- La cookie web `luxury_session` conserva `HttpOnly`, `SameSite=Strict`, `Secure` por defecto y `Path=/auth/session` en Spring. Nginx ya reescribe el `Path` a `/api/auth/session`; el sitio del panel debe ser el origen externo de la petición. El navegador envía `Sec-Fetch-Site: same-origin`; si envía `Origin`, también tiene que coincidir. No se requiere `X-Session-Request` en el GET, ni Bearer ni parámetros de consulta. Los POST de sesión conservan su propio contrato.
- Se exige sesión web vigente y el permiso efectivo de esa sede: cocina (`orders:kitchen`), despacho (`dispatch:write`) o admin local con `orders:read`, como en las bandejas REST. Una concesión global, `SUPPORT` o una membresía en otra sede no basta. Antes de enviar cada invalidación o heartbeat se comprueba de nuevo la cuenta, la sesión y la membresía. Al revocar cualquiera, se cierra el stream sin emitir otro frame cuando la revocación ya es visible en esa comprobación.
- `200 text/event-stream`, `Cache-Control: no-store`; el proxy desactiva el buffering y compresión para esta ruta. Cada evento se llama `orders-invalidated`, tiene `data: {}` y un `id` opaco. Si aún no hay revisión, el campo `id:` va vacío. Si falta `Last-Event-ID`, o si no identifica el cursor actual de esa sede, se emite una invalidación inicial. Si coincide, se envía un comentario `:heartbeat`; EventSource se encarga de reenviar su último ID al reconectar. No hay reproducción histórica.
- El servidor consulta el cursor cada dos segundos. Si no hay mensajes, escribe un heartbeat cada diez segundos y comprueba así si el cliente se ha desconectado. La duración es de dos minutos por conexión; el primer frame anuncia `retry:5000`. Hay hasta cuatro conexiones por cuenta y 64 por réplica (`429` si se alcanza un límite). Al parar una réplica se interrumpen sus streams; las demás pueden continuar.

El consumidor reutiliza `OrderEventInbox`: los duplicados no cambian el cursor y un hueco detiene la partición según [EVT-01](README.events.md). Los sobres válidos de `order.created`, `order.state-changed` y `dispatch.assignment-accepted` invalidan la sede que consta en el pedido local. `message.created` avanza la secuencia del inbox sin invalidar. El upsert serializa por sede y confirma el cursor con la marca del inbox; varias actualizaciones pueden converger en un solo refetch. Para recuperar un hueco se puede usar el replay de EVT-01 con `OrderUpdateConsumer::project`; hace falta recuperar el predecesor si quedó fuera de retención.

El stream cubre cambios respaldados por esos eventos. No observa escrituras directas a la base, ofertas sin evento ni fallos del broker. Un heartbeat confirma la conexión al backend; no confirma que Kafka esté al día. Cocina y Despacho releen por REST al recibir una señal y mantienen una reconsulta cada 30 segundos. Una escritura en curso o un conflicto pendiente de revisión tiene prioridad sobre el refresco automático.

## Reproducir con PostgreSQL, Kafka y el proxy

Usa una base desechable con PostGIS instalado y [Kafka local con el tópico creado](README.events.md). Configura `DB_URL`, `DB_USER`, `DB_PASSWORD`, `JWT_SECRET` y `KAFKA_BOOTSTRAP_SERVERS` para ambos procesos. Desde `luxurydelivery/` ejecuta `./mvnw -DskipTests package`. En dos terminales, arranca el mismo jar en los puertos **15843** y **15844**:

```bash
SPRING_PROFILES_ACTIVE=postgres,events,order-updates \
SERVER_ADDRESS=127.0.0.1 SERVER_PORT=15843 SERVER_FORWARD_HEADERS_STRATEGY=framework \
APP_WEB_ORIGIN=http://127.0.0.1:15845 APP_AUTH_COOKIE_SECURE=false \
java -jar target/luxurydelivery-0.0.1-SNAPSHOT.jar
```

En local, el Nginx de `luxurydelivery-frontend/nginx.conf.template` puede escuchar en `127.0.0.1:15845`: sustituye `${WEB_PUBLIC_SCHEME}` por `http`, quita el resolver de Docker del bloque `upstream` y cambia `server api:8080 resolve;` por `server 127.0.0.1:15843;` y `server 127.0.0.1:15844;`. Apunta `root` a un directorio con `index.html` para que el navegador pueda abrir el origen del panel. Si quieres identificar qué réplica atiende cada conexión, registra `$upstream_addr` en el log local. Deja `APP_AUTH_COOKIE_SECURE=false` solo para esta prueba HTTP en loopback.

Para probar el refresco desde el panel, compila desde `luxurydelivery-frontend/`:

```bash
npm ci
npm run build -- --configuration development,operations-kitchen --define 'ADMIN_API_BASE_URL="/api"'
```

Apunta el `root` de Nginx a `dist/luxurydelivery-frontend-operations-kitchen/browser`
y abre `/operations/kitchen` o `/operations/dispatch` desde el origen del proxy.
Con `npm start` directo, los tableros usan la reconsulta REST.

Una vez aplicada V110, ejecuta sobre la base de prueba:

```sql
SET search_path TO delivery, public;
INSERT INTO restaurant (id, name, rating, active) VALUES (60201, 'MSG-02 local', 0, true);
INSERT INTO usuario (id, username, name, surnames, password, active)
VALUES (60201, 'msg02.cocina', 'Cuenta', 'Local',
        '$2a$10$WmypLlYwxXoHAuIA75E.D.BTEpbikvO51JHhfTU9ClVsAWGGJ0Yj.', true);
INSERT INTO employee (id, is_boss, restaurant_id) VALUES (60201, false, 60201);
INSERT INTO user_roles VALUES (60201, 2);
INSERT INTO restaurant_membership (id, user_id, restaurant_id, role)
VALUES (gen_random_uuid(), 60201, 60201, 'KITCHEN');
INSERT INTO orders (id, restaurant_id, state_order, payment_status, verified_payment, active, version, create_date, accept_by)
VALUES (60201, 60201, 'PENDING', 'CAPTURED', true, true, 0, now(), now() + interval '10 minute');
```

Desde Bash, autentícate por el proxy con la contraseña ficticia de la demo, conserva la cookie en un archivo temporal y abre el SSE:

```bash
origin=http://127.0.0.1:15845
jar=$(mktemp)
trap 'rm -f "$jar"' EXIT
curl -fsS -c "$jar" -o /dev/null -H 'X-Session-Request: 1' \
  -H 'Content-Type: application/json' \
  -d '{"username":"msg02.cocina","password":"SoloDemo24!"}' \
  "$origin/api/auth/session/login"
curl -fsSN -b "$jar" -H 'Sec-Fetch-Site: same-origin' \
  "$origin/api/auth/session/order-updates/60201"
```

El cliente de consola imita el metadato que añade el navegador. Debe aparecer `orders-invalidated` con `data: {}` y, después, `:heartbeat`. Con la conexión abierta, publica el siguiente registro con una clave igual al ID del pedido:

```bash
"$EVT01_KAFKA_HOME/bin/kafka-console-producer.sh" \
  --bootstrap-server "$KAFKA_BOOTSTRAP_SERVERS" --topic orders.events.v1 \
  --property parse.key=true --property 'key.separator=|' <<'EOF'
60201|{"eventId":"f9b9f998-2756-48ce-8b2d-366e889283ab","eventType":"order.created","schemaVersion":1,"aggregateId":"60201","aggregateVersion":0,"eventSequence":1,"occurredAt":"2026-01-01T00:00:00Z","correlationId":"ca1eca7a-3832-4c61-86f1-70ee4af1ed77","payload":{"state":"PENDING"}}
EOF
```

Debe llegar otro `orders-invalidated`, ahora con un ID opaco. Publicar exactamente el mismo registro deja el mismo cursor. Al reconectar en cualquiera de las réplicas con `-H "Last-Event-ID: $cursor"` y ese valor, el primer frame contiene un comentario de heartbeat; al omitir el header o usar otro valor vuelve a invalidar. El POST a `/api/auth/session/logout` con la cookie y `X-Session-Request: 1` cierra las conexiones durante la siguiente comprobación.

### Suite de integración

```bash
EVT01_KAFKA_HOME=/ruta/a/kafka_2.13-4.0.2 \
  ./mvnw -Dmsg02.postgres.tests=true -Dtest=PostgresOrderUpdateTests test
```

La suite usa `DB_URL`, `DB_USER` y `DB_PASSWORD` de PostGIS. Arranca Kafka KRaft temporal, verifica un bloqueo concurrente con dos conexiones y abre SSE en dos réplicas reales. Sin `EVT01_KAFKA_HOME` solo ejecuta las pruebas PostgreSQL y HTTP de una réplica.
