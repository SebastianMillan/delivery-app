# Contratos de Luxury Delivery · BASE-03

`/api/v1` es el contrato objetivo para desarrollo en paralelo. Las fixtures son sintéticas y se pueden cargar en dobles; las rutas aún no están disponibles en Spring. El OpenAPI actual se conserva aparte para comprobar la compatibilidad de quienes siguen consumiendo la API existente.

## Rutas y convenciones para los consumidores

| Titular | Operación | Ruta |
| --- | --- | --- |
| AUTH | Identidad, roles y membresías de la sesión | `GET /api/v1/me` |
| CAT | Resolver cobertura para una dirección verificada | `POST /api/v1/coverage/checks` |
| ORD | Crear cotización a partir de una revisión del carrito | `POST /api/v1/quotes` |
| ORD / PAY | Crear y recuperar intento de checkout | `POST /api/v1/checkouts`, `GET /api/v1/checkouts/{checkoutId}` |
| ORD | Lista, detalle y comandos de pedido | `GET /api/v1/orders`, `GET /api/v1/orders/{orderId}`, `POST /api/v1/orders/{orderId}/actions` |
| DSP | Emitir y listar ofertas de un pedido (despacho) | `POST` y `GET /api/v1/orders/{orderId}/offers` |
| DSP | Disponibilidad, ofertas propias y respuesta a la oferta | `PUT /api/v1/rider/availability`, `GET /api/v1/rider/offers`, `POST /api/v1/rider/offers/{offerId}/actions` |
| DSP | Consultar encargo activo, leerlo por ID y operar recogida/entrega | `GET /api/v1/rider/assignment`, `GET /api/v1/assignments/{assignmentId}`, `POST /api/v1/assignments/{assignmentId}/actions` |
| DSP | Ver PIN de recepción (solo el cliente propietario mientras va en ruta) | `GET /api/v1/orders/{orderId}/delivery-pin` |

- Los IDs existentes (`userId`, `restaurantId`, `orderId`, `productId`) son cadenas decimales opacas. No se convierten en números en TypeScript. Las referencias nuevas (`addressId`, `quoteId`, `checkoutId`, `offerId`, `assignmentId`) y `cartRevision` son UUID. Los IDs de fixtures no identifican datos de un backend operativo.
- Versiones y secuencias son enteros seguros en JavaScript; las fechas se intercambian en ISO 8601 con zona horaria. El dinero se expresa con moneda ISO 4217 y unidades menores enteras (`1090`, `EUR`).
- Para listas: `page` empieza en `0`, `size` por defecto `20`, máximo `100`; la respuesta incluye `items`, `page`, `size` y `hasNext`.
- Para reintentos de checkout, conservar la cabecera `Idempotency-Key` (UUID); para comandos, conservar `requestId` (UUID), cuerpo y actor. Enviar `expectedVersion` del recurso que recibe el comando. Misma clave con otro cuerpo o versión obsoleta devuelve `409`; volver a leer y revisar la intención antes de una acción nueva.
- `/me` devuelve `userId`, `globalRoles`, `permissions` globales y `memberships` con `restaurantId`, `roles` y `permissions` locales. El ámbito se verifica en servidor. Las vistas de pedido usan `view=CLIENT|KITCHEN|DISPATCH|RIDER|SUPPORT`; elegir una vista o sede nunca otorga permisos.
- Los errores son `application/problem+json` con `type`, `title`, `status`, `code` y `traceId`. `401`: sesión ausente o inválida; `403`: actor sin permiso para esa operación; `404`: recurso inexistente o fuera del ámbito; `409`: conflicto con el estado actual; `422`: petición válida que no se puede aplicar.
- Kafka: `orders.events.v1` con clave `orderId` (igual a `aggregateId`), `eventId` estable para deduplicar y `eventSequence` creciente por pedido. Los mensajes llevan referencias opacas y estados, sin direcciones, coordenadas, texto libre, PIN, tokens ni datos de pago del proveedor.

La fixture de identidades está en [`fixtures/identities.json`](fixtures/identities.json). Referencias fijas del recorrido: restaurante `"101"`, segundo restaurante `"102"`, pedido `"201"`; cliente `"101"`, cocina `"102"`, despacho `"103"`, soporte `"104"`, riders `"105"`/`"106"`, cocina de la segunda sede `"107"`, admin local `"108"` y admin de plataforma `"109"`. Los IDs solo son únicos dentro de su tipo.
