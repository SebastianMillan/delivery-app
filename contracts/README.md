# Contratos de Luxury Delivery · BASE-03

`/api/v1` es el contrato objetivo para desarrollo en paralelo. Spring sirve el catálogo público por código postal y, con Bearer legado, [`/api/v1/me`](../luxurydelivery/auth-01.md), catálogo administrativo, cotizaciones e intentos. [`mobile-oidc`](../luxurydelivery/auth-02.md) añade Bearer OIDC para `/api/v1/me`. [GEO-01](../luxurydelivery/geo-01.md) sirve direcciones y cobertura en el sandbox. El OpenAPI legacy se conserva aparte para verificar la compatibilidad.

| Archivo | Alcance |
| --- | --- |
| [`openapi.yaml`](openapi.yaml) | HTTP objetivo, parámetros, seguridad, operaciones y vistas por actor. |
| [`asyncapi.yaml`](asyncapi.yaml) | Canal Kafka, clave y esquema de los eventos iniciales. |
| [`legacy/springdoc.json`](legacy/springdoc.json) | Captura de `/api-docs` tras la migración a Spring Boot 4.2, 55 rutas. Solo se normaliza la URL de servidor que springdoc genera a partir de la petición y se ordenan las claves JSON. |
| [`generated/api-v1.d.ts`](generated/api-v1.d.ts) | Tipos TypeScript generados de OpenAPI: `paths`, `operations` y `components`. |

## Rutas y convenciones para los consumidores

| Titular | Operación | Ruta |
| --- | --- | --- |
| AUTH | Identidad, roles y membresías de la sesión | `GET /api/v1/me` |
| CAT | Explorar sedes y cartas activas por CP, sin sesión | `GET /api/v1/catalog/restaurants`, `GET /api/v1/catalog/restaurants/{restaurantId}/menu` |
| CAT | Explorar sedes abiertas con cobertura para una dirección verificada propia | `GET /api/v1/catalog/restaurants?addressId=…` |
| CAT | Leer una carta para una dirección verificada propia | `GET /api/v1/catalog/restaurants/{restaurantId}/menu?addressId=…` |
| CAT | Alta y baja lógica de sedes (plataforma) | `POST /api/v1/catalog/restaurants`, `PUT /api/v1/catalog/restaurants/{restaurantId}/deactivation` |
| CAT | Buscar productos, crear borrador y actualizar la publicación en una sede | `GET …/{restaurantId}/products`, `POST …/{restaurantId}/dishes`, `PUT …/{restaurantId}/products/{productId}/publication` (bajo `/api/v1/catalog/restaurants`) |
| GEO | Verificar y rectificar un destino sintético | `POST /api/v1/addresses` |
| CAT | Resolver cobertura para una dirección verificada | `POST /api/v1/coverage/checks` |
| CAT | Leer y reemplazar zona horaria, horarios, cierres y pausa de reparto | `GET` y `PUT /api/v1/coverage/restaurants/{restaurantId}/policy` |
| ORD | Crear cotización a partir de una revisión del carrito | `POST /api/v1/quotes` |
| ORD / PAY | Crear y recuperar intento de checkout | `POST /api/v1/checkouts`, `GET /api/v1/checkouts/{checkoutId}` |
| ORD | Lista, detalle y comandos de pedido | `GET /api/v1/orders`, `GET /api/v1/orders/{orderId}`, `POST /api/v1/orders/{orderId}/actions` |
| DSP | Seleccionar riders elegibles por sede (despacho) | `GET /api/v1/dispatch/restaurants/{restaurantId}/eligible-riders` |
| DSP | Emitir y listar ofertas de un pedido (despacho) | `POST` y `GET /api/v1/orders/{orderId}/offers` |
| DSP | Disponibilidad, ofertas propias y respuesta a la oferta | `PUT /api/v1/rider/availability`, `GET /api/v1/rider/offers`, `POST /api/v1/rider/offers/{offerId}/actions` |
| DSP | Consultar encargo activo, leerlo por ID y operar recogida/entrega | `GET /api/v1/rider/assignment`, `GET /api/v1/assignments/{assignmentId}`, `POST /api/v1/assignments/{assignmentId}/actions` |
| DSP | Ver PIN de recepción (solo el cliente propietario mientras va en ruta) | `GET /api/v1/orders/{orderId}/delivery-pin` |
| GEO | Consultar la última posición durante el reparto | `GET /api/v1/orders/{orderId}/tracking` (titular), `GET /api/v1/assignments/{assignmentId}/location` (titular y rider) |
| GEO | Publicar una muestra privada del encargo | `PUT /api/v1/assignments/{assignmentId}/location` (rider) |
| MSG | Encontrar el chat vigente de un pedido propio | `GET /api/v1/orders/{orderId}/chat-assignment` |
| MSG | Leer y enviar texto entre cliente titular y rider vigente | `GET` y `POST /api/v1/assignments/{assignmentId}/messages` |
| MSG | [Consultar avisos de pedidos propios y activos](../luxurydelivery/msg-01.md) | `GET /api/v1/notifications` |
| MSG | [Escuchar invalidaciones de pedidos de una sede con la sesión web](../luxurydelivery/msg-02.md) | `GET /api/auth/session/order-updates/{restaurantId}` |

- Los IDs existentes (`userId`, `restaurantId`, `orderId`, `productId`) son cadenas decimales opacas. No se convierten en números en TypeScript. Las referencias nuevas (`addressId`, `quoteId`, `checkoutId`, `offerId`, `assignmentId`) y `cartRevision` son UUID. Los IDs de fixtures no identifican datos de un backend operativo.
- Versiones y secuencias son enteros seguros en JavaScript; las fechas se intercambian en ISO 8601 con zona horaria. El dinero se expresa con moneda ISO 4217 y unidades menores enteras (`1090`, `EUR`).
- Para listas: `page` empieza en `0`, `size` por defecto `20`, máximo `100`; la respuesta incluye `items`, `page`, `size` y `hasNext`.
- Para reintentos de checkout, conservar la cabecera `Idempotency-Key` (UUID); para comandos, conservar `requestId` (UUID), cuerpo y actor. Enviar `expectedVersion` del recurso que recibe el comando. Misma clave con otro cuerpo o versión obsoleta devuelve `409`; volver a leer y revisar la intención antes de una acción nueva.
- `/me` devuelve `userId`, `globalRoles`, `permissions` globales y `memberships` con `restaurantId`, `roles` y `permissions` locales. El ámbito se verifica en servidor. Las vistas de pedido usan `view=CLIENT|KITCHEN|DISPATCH|RIDER|SUPPORT`; elegir una vista o sede nunca otorga permisos.
- El catálogo administrativo usa el Bearer actual de Spring. `catalog:admin` permite operar la carta de la sede activa y `platform:admin` permite crear o dar de baja sedes. `DRAFT`, `PAUSED` y `SOLD_OUT` retiran el producto de la carta pública y de la compra sin darle de baja.
- La política de reparto precisa está disponible con PostgreSQL y el Bearer legado; exige `catalog:admin` para la sede activa. El panel lee `revision` incluso si `policy` es `null`, y guarda la política completa con `expectedRevision`. Si recibe `409`, debe volver a leer antes de guardar. La edición de polígonos y tarifas queda pendiente; la configuración por CP conserva su propia política.
- Los errores son `application/problem+json` con `type`, `title`, `status`, `code` y `traceId`. `401`: sesión ausente o inválida; `403`: actor sin permiso para esa operación; `404`: recurso inexistente o fuera del ámbito; `409`: conflicto con el estado actual; `422`: petición válida que no se puede aplicar.
- Kafka: `orders.events.v1` con clave `orderId` (igual a `aggregateId`), `eventId` estable para deduplicar y `eventSequence` creciente por pedido. Los mensajes llevan referencias opacas y estados, sin direcciones, coordenadas, texto libre, PIN, tokens ni datos de pago del proveedor.

La fixture de identidades está en [`fixtures/identities.json`](fixtures/identities.json). Referencias fijas del recorrido: restaurante `"101"`, segundo restaurante `"102"`, pedido `"201"`; cliente `"101"`, cocina `"102"`, despacho `"103"`, soporte `"104"`, riders `"105"`/`"106"`, cocina de la segunda sede `"107"`, admin local `"108"` y admin de plataforma `"109"`. Los IDs solo son únicos dentro de su tipo.

### Exploración y carta

- El listado admite `typeId` y la carta `categoryId`. Ambos aceptan búsqueda literal por nombre (`search`, sin distinguir mayúsculas), `page` (0 a 1 000 000) y `size`. `GET /catalog/nearby` sigue siendo el contrato de la app actual.
- Enviar exactamente `postalCode` o `addressId`; se rechazan parámetros desconocidos o repetidos, incluidas las coordenadas. Por CP, la consulta es anónima (`APPROXIMATE_POSTAL_CODE`): el listado conserva sedes activas con carta publicada y la carta sigue visible si la sede está cerrada o en pausa. Una sede inexistente, interna, inactiva o de otro CP devuelve el mismo `404` al consultar la carta.
- Con `addressId`, usar el Bearer actual de Spring con el permiso `checkout:write`. El servidor resuelve solo la dirección verificada del titular y comprueba su punto con PostGIS. El listado `VERIFIED_ADDRESS` solo incluye sedes abiertas con carta publicada y zona aplicable. Aplica filtros y cobertura antes de paginar y, si no hay sedes disponibles, devuelve `NO_ADDRESS_RESULTS`. La tarifa y el plazo se toman de la zona ganadora.
- En la carta precisa, un cierre o pausa devuelve `items: []`, `emptyState.code: DELIVERY_UNAVAILABLE` y no confirma pertenencia a la zona. Una sede fuera de zona en la carta o una dirección ajena, inexistente o no verificada devuelven `404` sin datos de la dirección. Sin adaptadores devuelve `503`; no vuelve a CP. La compra revalida la cobertura al cotizar.
- Las fixtures `public-catalog-*` y `public-menu-*` cubren la exploración por CP y la carta consultada para una dirección verificada.

### Ámbitos y vistas de ejemplo

| Rol efectivo | Ámbito | Vista operativa y datos |
| --- | --- | --- |
| `CLIENT` | Cuenta propietaria | `CLIENT`: líneas, totales, ventana y reembolso. Puede cotizar, iniciar checkout, cancelar si se permite y ver el PIN durante la entrega. |
| `KITCHEN` | Membresía de la sede | `KITCHEN`: líneas, plazo de aceptación y acciones de cocina. No recibe destino ni datos de pago. |
| `DISPATCHER` | Membresía de la sede | `DISPATCH`: estado de despacho, referencia de asignación y ofertas del pedido. Emite ofertas y puede desasignar antes de la recogida. |
| `SUPPORT` | Membresía de la sede | `SUPPORT`: seguimiento y estado de reembolso. La excepción de entrega requiere caso abierto, motivo y auditoría. |
| `RIDER` | Oferta propia o asignación autorizada | `RIDER` y recursos de reparto. El destino se entrega durante el encargo al rider vigente; el historial y las ofertas lo omiten. |
| `RESTAURANT_ADMIN` | Membresía de la sede | Administra catálogo y personal. Puede leer cocina/despacho de su sede con permiso efectivo, sin poderes de plataforma. |
| `PLATFORM_ADMIN` | Plataforma | Aprovisionamiento y supervisión con auditoría y MFA. La fixture no le concede por defecto permisos para operar un encargo. |

El servidor vuelve a comprobar propiedad, sede, estado y permisos al leer o modificar. Para escribir, usar `availableActions` como indicación y confirmar el resultado con la respuesta. `AUTH-01/02` terminan invitaciones, sesión y revocación; este corte fija la forma de `/me`.

### Puntos de integración entre dominios

- **Cobertura → cotización:** un `addressId` identifica una dirección verificada del cliente. CAT devuelve elegibilidad, causa si está fuera, o tarifa, mínimo y ventana si sirve. ORD vuelve a consultar cobertura al cotizar; no acepta importe ni ventana del cliente.
- **Dirección → cobertura:** `verifyAddress` devuelve un `addressId` solo si el destino tiene un punto inequívoco y una ruta estimable. Si hay ambigüedad devuelve candidatos; reenviar la fixture elegida para obtener un ID. Un fallo sin estimación permite reintentar o cambiar de destino.
- **Checkout ↔ pagos:** ORD persiste el intento y la instantánea, y PAY abre sesión con `checkoutId` como referencia, importe exacto, moneda y plazo de servicio. PAY entrega a ORD un resultado verificado con referencia de cargo opaca, intento, importe, moneda e instante de captura. ORD valida correlación y activa un único pedido o deja `CLOSED_UNFULFILLED` sin `orderId` para tramitar el reembolso. El retorno del proveedor solo provoca reconsulta; no confirma el pago.
- **Despacho ↔ pedidos:** DSP decide ofertas, asignación y su versión; ORD decide el estado (`PENDING → IN_KITCHEN → READY → ON_DELIVERY → DELIVERED`, con cierres alternativos). La recogida exige `READY`, asignación vigente y ausencia de incidencia bloqueante; DSP valida asignación y PIN y solicita la transición a ORD. La API confirma el resultado después de persistirlo. La huella y `requestId` se conservan al cruzar el límite.
- **Eventos:** reintentos conservan `eventId`; la versión operativa `aggregateVersion` puede repetirse en eventos distintos del mismo pedido, mientras `eventSequence` siempre avanza. Un consumidor que exige causalidad detecta huecos antes de aplicar efectos. Los esquemas v1 cierran la forma de cada payload; para un cambio incompatible de un evento hay que pactar una versión y convivencia antes de publicarlo.

### Corte ORD-01

Las rutas de cotización e intentos usan Bearer, el carrito persistido (`/cart`) y cobertura precisa de PostgreSQL/PostGIS. Si falta `VerifiedAddressResolver` de GEO, cotizar o iniciar un intento nuevo devuelve `503`. Una cotización dura cinco minutos. El intento empieza en `PENDING_PAYMENT` sin `paymentUrl` ni `orderId`. Sin proveedor expira tras `payBy` (diez minutos como máximo, acotados por el inicio de la ventana). En el [sandbox Stripe](../luxurydelivery/pay-02.md), el POST encola la apertura y el cliente recupera la `paymentUrl` por GET autenticado cuando esté disponible. Después de `payBy` se oculta el enlace y se mantiene la revisión reservada hasta conciliar el resultado. Una captura verificada puede materializar un pedido de prueba; el cargo tardío se registra en el intento con devolución pendiente.

### Puerto interno ORD-02 para PAY

- En PostgreSQL, después de comprobar el propietario del intento, PAY llama a `CheckoutPaymentPort.prepare(checkoutId)` y confirma esa transacción antes de abrir una sesión externa. Devuelve el `paymentReference` estable, importe en céntimos, moneda y `payBy`. PAY conserva las referencias de cuenta y sesión del proveedor y usa `checkoutId` como clave estable para abrir o recuperar la sesión. Después de preparar el intento, el reloj local ya no libera la revisión.
- PAY solo llama a `confirm(VerifiedCapture)` tras verificar cuenta, sesión y cargo. Envía `checkoutId`, la referencia de pago correlacionada con la sesión, la referencia opaca del cargo (única por proveedor y cuenta), importe, moneda y el instante en que consta la captura. Si el proveedor no acredita cuándo capturó, PAY conserva el primer instante de verificación canónica como límite conservador; no usa la fecha de creación del cargo como sustituto. Reenviar la misma evidencia recupera el resultado anterior.
- Si consta la captura antes de `payBy` y aún no empezó la ventana prometida al procesarla, ORD materializa `PENDING` con pago `CAPTURED`, registra `order.created` v1 y consume la cesta si conserva la revisión comprada. Si se acredita fuera de plazo o la ventana ya empezó, persiste `CLOSED_UNFULFILLED` y la intención `REFUND_PENDING`, sin pedido ni evento de cocina. El puerto no ejecuta el reembolso ni autoriza reabrir sesiones preparadas.

### Lecturas operativas ORD-02

`GET /api/v1/orders` y `GET /api/v1/orders/{orderId}` sirven `view=KITCHEN|DISPATCH` con el Bearer de Spring. Se exige `orders:kitchen` o `dispatch:write` en la sede según la vista; un administrador con `orders:read` de esa sede puede consultar ambas. Una cuenta sin acceso a la vista recibe `403`. Al solicitar una sede o un pedido fuera de su ámbito recibe `404`. Sin sede explícita, la lista reúne las sedes autorizadas.

La lista ordena primero los pedidos más recientes (desempate por `orderId`). Sin `state`, cocina muestra `PENDING`, `IN_KITCHEN` y `READY`; despacho muestra `IN_KITCHEN`, `READY` y `ON_DELIVERY`. Con filtro explícito se puede consultar un estado concreto. Un `PENDING` solo aparece si su captura fue verificada o si está autorizado con la simulación habilitada. Cocina recibe las líneas activas del pedido, sin datos de entrega ni de pago. `availableActions` solo anuncia comandos que el actor puede ejecutar. Despacho y los lectores de sede sin `orders:kitchen` reciben un array vacío.

### Comandos ORD-02

`POST /api/v1/orders/{orderId}/actions` aplica `ACCEPT`, `REJECT` y `MARK_READY` con el permiso `orders:kitchen` en la sede del pedido. `CANCEL` se limita al cliente propietario de un `PENDING` elegible con `orders:cancel`. La respuesta usa `KitchenOrder` o `ClientOrder`. Las peticiones repetidas con la misma clave, actor, versión y contenido recuperan el estado actual. Si cambió la intención o la versión, se rechaza; un `ACCEPT` tardío devuelve `409` después de que se confirme el vencimiento.

`REJECT` y `CANCEL` exigen un motivo no vacío, con hasta 300 caracteres para conservar la auditoría existente. `DELAY` permanece en el contrato objetivo y aún devuelve `422`. Los cuatro comandos usan el escritor de ORD y publican `order.state-changed` v1 para pedidos con captura verificada.

### Disponibilidad y ofertas DSP-01

En el [perfil de despacho PostgreSQL](../luxurydelivery/dispatch-01.md), `PUT /api/v1/rider/availability` conserva el cuerpo `{ "available": true }` y admite `restaurantId` en la URL para elegir la sede. Las ofertas se emiten con `dispatch:write` de esa sede y caducan a los dos minutos. El rider solo lista ofertas propias vigentes, sin datos de entrega. Aceptar una oferta asigna el pedido mediante ORD, avanza su versión y registra `dispatch.assignment-accepted` v1. El reintento devuelve el mismo `assignmentId`; una oferta vencida o perdedora devuelve `409`.

El selector requiere `dispatch:write` de la sede solicitada. Devuelve `404` para sedes ajenas, inactivas, técnicas o inexistentes. La página contiene solo objetos `{ "riderId": "…" }` ordenados por ID ascendente. Las fixtures `dispatch-eligible-riders-*` muestran cómo usar esa misma referencia en `dispatch-offer`. La lista refleja el turno, la capacidad y el permiso efectivo actuales; emitir la oferta vuelve a comprobarlos.

### Recogida y prueba de entrega DSP-02 H1

Con el [perfil `delivery-proof`](../luxurydelivery/dispatch-02.md), el rider consulta su encargo y ejecuta `PICK_UP` y `DELIVER` por asignación. `PICK_UP` requiere `READY`; `DELIVER` requiere `ON_DELIVERY` y el PIN de seis dígitos de esa asignación. La persona propietaria consulta el PIN con `Cache-Control: no-store`; caduca a los treinta minutos de la recogida y se bloquea después de tres fallos. La respuesta del rider y los eventos omiten el PIN. Soporte, incidencias, desasignación v1 y excepciones de entrega quedan fuera de H1.

### Bandeja de avisos MSG-01

Con el [perfil `postgres,notifications`](../luxurydelivery/msg-01.md), `GET /api/v1/notifications` usa el Bearer legado y exige el rol efectivo `CLIENT`. Las fixtures `order-notices-first-page` y `order-notices-last-page` muestran las dos páginas de los eventos del pedido `"201"`. `eventId` identifica el aviso del cliente aunque se vuelva a entregar el evento.

### Invalidación operativa MSG-02

El [stream opt-in](../luxurydelivery/msg-02.md) usa la cookie HttpOnly existente del panel. `orders-invalidated` devuelve únicamente `{}` y un `id` opaco (vacío si la sede aún no tiene cursor). Un cursor ausente o distinto del último invalida de nuevo; con el cursor actual solo se emite un comentario de heartbeat hasta el siguiente cambio. Releer la lista o el detalle por `/api/v1/orders` con los permisos y la autenticación REST existentes. Las fixtures `order-updates-*` contienen el primer frame de cada caso.

## Usar las fixtures en un doble

[`fixtures/http.json`](fixtures/http.json) contiene intercambios seleccionables por `name`: `coverage-inside → quote → checkout-start → checkout-paid → kitchen-queue → kitchen-accept → dispatch-offer → rider-accept → kitchen-ready → rider-pickup → client-pin → rider-deliver → client-delivered`. También hay reintento de checkout, cargo tardío sin pedido, sede ajena, rider que pierde la oferta, PIN inválido y versión antigua. [`fixtures/events.json`](fixtures/events.json) contiene las claves y mensajes del mismo pedido.

Importa JSON directamente o usa el cargador en un test Node para obtener el método, URL, parámetros, headers y cuerpo:

```js
import { getExchange } from './fixtures/load.mjs';

const { actor, request, response } = getExchange('kitchen-queue');
// Vincula `request` con `response` en tu interceptor para la identidad `actor`.
```

Selecciona el intercambio por fase: el mismo método y URL puede devolver otro resultado más adelante. `getExchange('me-kitchen')` y los demás nombres `me-<actor>` reproducen `/me`; `no-session` devuelve `401` sin actor. Las horas son fijas (15 de enero de 2030); usa un reloj simulado si calculas vencimientos. El `paymentUrl` apunta a un dominio reservado y el PIN es ficticio. Los intercambios no incluyen credenciales ni simulan escrituras, Stripe, Kafka o autenticación.

### Chat por asignación MSG-03

Activa `postgres,dispatch,assignment-chat` para usar el Bearer legado. El cliente titular obtiene el `assignmentId` vigente con `getOrderChatAssignment`; el rider lo obtiene al aceptar la oferta o consultar su encargo con el perfil `delivery-proof`. Un pedido cerrado, sin asignación o fuera del ámbito, y un hilo revocado devuelven `404`. Una nueva asignación empieza vacía, incluso si vuelve el mismo rider. Las respuestas privadas usan `Cache-Control: no-store`.

El envío admite hasta 1.000 caracteres Unicode y 16 KiB de JSON, sin texto vacío, controles (salvo tabulación y saltos de línea) ni otros campos. Genera un `clientMessageId` UUID por envío y reutilízalo con el mismo texto exacto ante un resultado incierto. El límite es de 500 mensajes nuevos por hilo. Para leer, arranca en `after=0`: `limit` admite 1–100 entradas, por defecto 20. Conserva `nextAfter` para continuar o consultar mensajes posteriores y vuelve a `0` al cambiar de asignación. `message.created` incluye solo `messageId` en el payload de Kafka. Las fixtures `client-chat-*` y `rider-chat-*` muestran el envío, el reintento, el cierre y un hilo nuevo tras reasignar.

Flyway aplica V115 después de V110 de MSG-02. Para probar con PostgreSQL/PostGIS, desde `luxurydelivery/` ejecuta `./mvnw -Dmsg03.postgres.tests=true -Dtest=PostgresAssignmentChatTests test` con `DB_URL`, `DB_USER` y `DB_PASSWORD` de una base de pruebas. Si defines `EVT01_KAFKA_HOME`, también se prueba con Kafka real.

### Última posición del encargo GEO-02

El [seguimiento local](../luxurydelivery/geo-02.md) usa `postgres,dispatch,assignment-tracking` y Bearer legado. Solo acepta muestras por `PUT` JSON de la asignación del rider en reparto. El `204` confirma la última muestra o su reintento exacto; tras `429`, respeta `Retry-After` y envía la muestra más reciente. Ante `409` puedes reconsultar la posición vigente; ante `404` descarta la muestra y su asociación con el encargo. Nunca reenvíes una muestra pendiente a otro `assignmentId`.

Las lecturas privadas distinguen `CURRENT`, `LAST_KNOWN` y `UNAVAILABLE`. Las fixtures `client-tracking-*` y `rider-tracking-*` usan el mismo `assignmentId` de `rider-pickup` y `rider-deliver`. Las posiciones solo aparecen en el JSON privado, nunca en parámetros ni en `events.json`.

## Generar, validar y comparar

Con Node.js 24, desde `contracts/`:

```bash
npm ci --ignore-scripts
npm run generate
npm run check
```

`check` comprueba que la generación coincide con Git y valida fixtures y esquemas, incluidos parámetros, respuestas sin cuerpo, tipos de error, secuencia Kafka y rechazo de campos personales. Importa los tipos desde `generated/api-v1.d.ts` para tipar tu cliente HTTP; `paths` incluye los parámetros y respuestas por método y ruta.

Para comprobar cambios incompatibles en v1, compara contra la revisión que ya consumen los demás equipos, desde `contracts/`:

```bash
(
  set -e
  base="$(mktemp)"
  trap 'rm "$base"' EXIT
  git show HEAD:contracts/openapi.yaml > "$base"
  npm run check:compat -- "$base" openapi.yaml
)
```

El ejemplo compara cambios locales; para una rama ya confirmada, sustituye `HEAD` por el commit base. Compara versiones del mismo contrato: `openapi.yaml` con otra versión de v1; una captura de springdoc con otra captura de springdoc. Los controles de esquema no sustituyen la prueba real de autorización, idempotencia, concurrencia ni integración.

Al comparar el listado con `c654782` o la carta con `21d61fa`, `oasdiff --flatten-allof` avisa del nuevo `oneOf`. La primera rama conserva el esquema anterior y la segunda queda reservada a `addressId`. Los valores de `coverageMode` son excluyentes; las pruebas de contrato comprueban que cada respuesta valida solo en su rama.

La captura de Spring Boot 3.5 permanece en `e2db35e:contracts/legacy/springdoc.json`.
Springdoc 3.3 publica formatos y límites que ya figuraban en los tipos Java,
y marcas de campos requeridos en las respuestas paginadas. El cambio está
limitado a 12 esquemas: las rutas, operaciones y seguridad son idénticas.
Los consumidores que regeneren validadores de peticiones verán esos límites
explícitos.

Para recapturar la API actual, arranca el backend local como indica `readme.md` en la raíz y ejecuta:

```bash
(
  set -e
  current="$(mktemp)"
  trap 'rm "$current"' EXIT
  npm run capture:legacy -- http://127.0.0.1:8080/api-docs "$current"
  npm run check:compat -- legacy/springdoc.json "$current"
)
```
