<div align="center">
  <img src="luxurydelivery-frontend/public/luxury-mark.svg" width="72" height="72" alt="">
  <h1>Luxury Delivery</h1>
  <p>Plataforma de reparto de restauración con catálogo por código postal, panel de administración y una API compartida para gestionar los pedidos.</p>
  <p>
    <a href="#instalación-y-arranque">Arranque rápido</a> ·
    <a href="#análisis-funcional">Funcionalidades</a> ·
    <a href="#arquitectura">Arquitectura</a> ·
    <a href="#infraestructura-y-montaje">Montaje</a> ·
    <a href="#documentación-de-la-api">API</a> ·
    <a href="#pruebas-y-cobertura">Pruebas</a>
  </p>
</div>

> [!NOTE]
> El entorno `demo` incluye restaurantes ficticios en Sevilla y Cádiz, cuentas para cada rol y pedidos en distintas fases. El pago es simulado y los datos se reinician al parar el backend.

## El proyecto de un vistazo

| Módulo | Qué ofrece | Tecnologías | Entrada local |
| --- | --- | --- | --- |
| [**API**](luxurydelivery/) | Sesiones, catálogo, carrito, cotización y ciclo de pedidos por roles. | Java 21 · Spring Boot 4.2.0 · Spring Security · Spring Data JPA · H2 · OpenAPI | [Swagger UI](http://localhost:8080/swagger-ui/index.html) |
| [**Administración**](luxurydelivery-frontend/) | Vista general del catálogo, gestión de fichas y perfil de cuenta. | Angular 21 · Tailwind CSS 4 · PrimeNG en las dependencias | [Inicio de sesión](http://localhost:4200/login) |
| [**App de cliente**](luxurydelivery-customer-app/) | Exploración por zona, cartas, carrito, compra simulada y consulta de pedidos. | Angular 22 · Ionic 9 · Capacitor 9 · Tailwind CSS 4 | [Explorar](http://localhost:4300) |
| [**App de reparto**](luxurydelivery-rider-app/) | Acceso y disponibilidad con invitaciones ficticias en modo demo. | Angular 22 · Ionic 9 · Capacitor 9 | [Reparto](http://localhost:4400) |

Las fotografías del catálogo de demostración son ilustrativas y proceden de [Unsplash](https://unsplash.com/license).

## Instalación y arranque

### Requisitos

- **JDK 21 (Temurin).** Selecciona la versión de [`.java-version`](.java-version) en `JAVA_HOME` y comprueba `java -version`. El [Maven Wrapper](luxurydelivery/.mvn/wrapper/maven-wrapper.properties) fija Maven 3.9.10.
- **Node.js y npm.** Usa las versiones exactas de [`.nvmrc`](.nvmrc) y [`.npm-version`](.npm-version) en los dos módulos Angular.
- **Git y OpenSSL.** Los ejemplos usan una terminal Bash; OpenSSL genera el secreto local del JWT.

```bash
git clone https://github.com/SebastianMillan/delivery-app.git
cd delivery-app
```

Selecciona Node y npm desde la raíz (ejemplo con `nvm`). Activa esa versión de Node en cada terminal que uses para Angular:

```bash
nvm install
nvm use
npm install --global "npm@$(cat .npm-version)"
node --version
npm --version
```

### Compatibilidad de la base

- **API:** Spring Boot 4.2 y springdoc 3.3 se verifican con Java 21. La migración preserva las rutas de la API anterior y el formato de la huella de checkout.
- **Interfaces:** [Angular 21 y 22 son líneas soportadas](https://angular.dev/reference/versions). Las versiones fijadas usan TypeScript 5.9 en el panel y 6.0 en la app cliente; Node 24.22.1 satisface los requisitos de ambas.
- **Capacitor 9:** es una [línea activa](https://capacitorjs.com/docs/main/reference/support-policy) y [requiere Node 24 o superior](https://capacitorjs.com/docs/getting-started/environment-setup). La CI compila la app web; la compilación nativa requiere además el SDK correspondiente.

### Catálogo de demostración

**1. Arranca la API** desde la raíz, en su propia terminal:

```bash
cd luxurydelivery
JWT_SECRET="$(openssl rand -hex 32)" SPRING_PROFILES_ACTIVE=demo ./mvnw spring-boot:run
```

Spring arranca en `127.0.0.1:8080`. Cuando termine de iniciar, comprueba el catálogo público sin credenciales:

```bash
curl -fsS 'http://localhost:8080/catalog/nearby?postalCode=41001'
```

**2. Arranca el panel web** en otra terminal, desde la raíz:

```bash
cd luxurydelivery-frontend
npm ci
npm start
```

Abre [localhost:4200/login](http://localhost:4200/login) e inicia sesión como `demo.admin`.

Para probar **Cocina y Despacho con datos ficticios**, ejecuta `npm start -- --configuration operations-demo`
en el panel en lugar de `npm start` y abre [Cocina demo](http://localhost:4200/demo/operations/kitchen).
Acepta el pedido, márcalo listo y pasa a Despacho para ofrecerlo. Para comprobar un conflicto,
pulsa **Simular cambio concurrente**, intenta una acción y usa **Recargar cola** para volver a leer
la versión del pedido. Esta variante no necesita API ni sesión; los datos se reinician al refrescar
la página. Las horas son de muestra y las ofertas no llegan a ningún repartidor.

**3. Arranca la app cliente** en una tercera terminal, desde la raíz:

```bash
cd luxurydelivery-customer-app
npm ci
npm start
```

Abre [localhost:4300](http://localhost:4300). Prueba `41001` para Sevilla o `11001` para Cádiz; puedes explorar en modo invitado. La app recuerda el último código postal consultado.

Para hacer un pedido, abre una carta, entra como `demo.catalogo` y añade un producto. En **Carrito**, indica la calle, la localidad y el código postal que cubre ese restaurante. Pulsa **Revisar pedido** para ver el total y la franja estimada antes de confirmar el pago simulado. Puedes consultar el resultado en **Mis pedidos**.

#### Cuentas del entorno `demo`

Todas usan la contraseña ficticia `SoloDemo24!`.

| Cuenta | Rol | Escenario de prueba |
| --- | --- | --- |
| `demo.admin` | `ADMIN` | Gestionar el catálogo desde el panel; configurar reparto, asignar repartidores y resolver incidencias desde la API. |
| `demo.carta` | `RESTAURANT_ADMIN` | Gestionar la [carta de Marea de Sal](http://localhost:4200/carta) (`102`, Cádiz), con borradores, publicación, pausa y agotados. |
| `demo.catalogo` | `CLIENT` | Explorar, cotizar y crear un pedido de Bruma de Luna (`101`, Sevilla). |
| `demo.cocina` | `EMPLOYEE` | Aceptar pedidos de Bruma de Luna y marcar la preparación como lista. |
| `demo.reparto`, `demo.reparto.2` | `RIDER` | Confirmar asignaciones, recoger y entregar pedidos. Sus identificadores son `105` y `106`. |
| `demo.otrocliente`, `demo.cocina.cadiz` | `CLIENT`, `EMPLOYEE` | Probar el circuito de Marea de Sal (`102`, Cádiz) y el aislamiento de pedidos entre cuentas y restaurantes. |

<details>
<summary>Arrancar sin el catálogo ficticio</summary>

Desde `luxurydelivery/`:

```bash
JWT_SECRET="$(openssl rand -hex 32)" SERVER_ADDRESS=127.0.0.1 APP_AUTH_COOKIE_SECURE=false ./mvnw spring-boot:run
```

Este arranque carga [`import.sql`](luxurydelivery/src/main/resources/import.sql) y deja desactivada la creación de pedidos con pago simulado. Las cuentas `demo.*` y el catálogo de Sevilla y Cádiz requieren el perfil `demo`.

</details>

<details>
<summary>Resolver problemas de arranque local</summary>

| Síntoma | Qué revisar |
| --- | --- |
| El backend no arranca | Comprueba `java -version`, `JAVA_HOME`, `JWT_SECRET` y que el puerto `8080` esté libre. |
| El catálogo está vacío en `41001` | Comprueba que la API arrancó con `SPRING_PROFILES_ACTIVE=demo` y que el proxy apunta a esa instancia. |
| La app carga el catálogo, pero no inicia sesión | Comprueba el origen web permitido y reinicia `npm start` si cambiaste `proxy.conf.cjs` o `CUSTOMER_API_PROXY_TARGET`. Usa `localhost` en las URLs del navegador. |
| La confirmación devuelve `503` | El pago simulado no está habilitado en esa instancia. Arranca con el perfil `demo`. |

</details>

## Análisis funcional

| Actor | Qué puede hacer | Interfaz |
| --- | --- | --- |
| Invitado | Buscar restaurantes que reparten en un código postal, filtrar por cocina o por «Abiertos ahora», y abrir una carta con precios y alérgenos. | App de cliente; la consulta de catálogo también es pública en la API. |
| Cliente (`CLIENT`) | Iniciar sesión, editar el carrito de un único restaurante, cotizar, confirmar con pago simulado y consultar los pedidos propios. | App de cliente; la cancelación mientras el pedido está pendiente se ofrece en la API. |
| Cocina (`EMPLOYEE`) | Gestionar pedidos de su restaurante: aceptar, rechazar, marcar como listos, informar retrasos o incidencias. | API. |
| Repartidor (`RIDER`) | Ver pedidos asignados, aceptar la asignación, confirmar recogida y entrega, y reportar incidencias según la fase. | API. |
| Administración (`ADMIN`) | Consultar y gestionar productos, categorías, alérgenos, tipos, restaurantes, platos y bebidas; operar el despacho y configurar el reparto. | Panel web para catálogo y perfil; API para despacho y reparto. |

### Ciclo del pedido

```mermaid
stateDiagram-v2
    [*] --> PENDING: Confirmar pedido
    PENDING --> IN_KITCHEN: ACCEPT
    IN_KITCHEN --> READY: MARK_READY
    READY --> ON_DELIVERY: PICK_UP
    ON_DELIVERY --> DELIVERED: DELIVER
    PENDING --> CANCELLED: REJECT o CANCEL
    IN_KITCHEN --> CANCELLED: CANCEL
    READY --> CANCELLED: CANCEL
    ON_DELIVERY --> NOT_DELIVERED: FAIL_DELIVERY
```

Entre la aceptación en cocina y la recogida, administración asigna un repartidor y este confirma la asignación. Antes de recogerlo, el pedido debe estar en `READY` y sin una incidencia abierta. El detalle devuelve `availableActions` según el actor y el estado del pedido.

El estado del pago evoluciona por separado. El simulador lo deja en `AUTHORIZED` al crear el pedido y en `CAPTURED` cuando cocina lo acepta. Si se cierra antes de la captura, pasa a `RELEASED`. Si se cancela tras la captura o falla la entrega, queda en `REFUND_PENDING` hasta que administración ejecuta `CONFIRM_REFUND`.

## Arquitectura

El panel y la app cliente consumen una única API REST. El backend se organiza por dominio; la lógica de negocio vive en los servicios y la persistencia se resuelve con JPA.

```mermaid
flowchart LR
    Admin["Panel web · Angular"] -->|"HTTP + sesión web"| API["API REST · Spring Boot"]
    Cliente["App cliente · Ionic / Angular"] -->|"HTTP · proxy /api en desarrollo"| API
    Nativa["Android / iOS · Capacitor"] -.->|"HTTPS · empaquetado nativo"| API
    Swagger["Swagger UI / cliente HTTP"] -->|"JSON + Bearer cuando aplica"| API
    API -->|"Spring Data JPA / Hibernate"| DB[("PostgreSQL/PostGIS · H2 en demo")]
```

| Ubicación | Responsabilidad |
| --- | --- |
| [Paquetes Java](luxurydelivery/src/main/java/com/deliverysl/luxurydelivery/) | `controller` expone las rutas, `service` aplica reglas y transacciones, `repository` consulta las entidades. Los DTO y mapeadores definen lo que cruza el contrato HTTP. |
| [Panel web: `src/app/`](luxurydelivery-frontend/src/app/) | `features/` contiene pantallas, modelos y servicios por área. `core/` concentra configuración HTTP, sesión, guards e interceptores. |
| [App cliente: `src/app/`](luxurydelivery-customer-app/src/app/) | `features/` organiza exploración, cartas, acceso, carrito y pedidos. `core/` concentra el transporte HTTP, la sesión y la URL de la API. |
| [Recursos del backend](luxurydelivery/src/main/resources/) | Configuración común, datos base y perfil de demostración. |

## Análisis técnico

### Catálogo, carrito y cotización

- **Cobertura.** La consulta pública usa el código postal configurado en el restaurante. La disponibilidad para pedir depende de si acepta pedidos y del horario de `Europe/Madrid`. El cálculo es por código postal, sin GPS ni distancias.
- **Carrito.** Se guarda en el servidor por cliente y admite productos de un solo restaurante: hasta 30 referencias y 25 unidades por referencia. Su `revision` cambia con cada edición; una revisión obsoleta devuelve `409` para que se vuelva a cargar el carrito.
- **Cotización.** El servidor comprueba cobertura, horario y disponibilidad de los productos. Calcula el subtotal, la tarifa de reparto y el total en EUR. La ventana estimada empieza tras el plazo configurado por el restaurante y dura 15 minutos. Al confirmar se recalcula la cotización y se compara su `quoteKey`.
- **Confirmación.** En el checkout desde el carrito, crear el pedido y consumir la cesta ocurren en la misma transacción. Repetir el mismo `requestId` con el mismo contenido devuelve el pedido existente. Las líneas guardan nombre, precio unitario y alérgenos para conservar el histórico aunque cambie la carta.
- **Concurrencia.** Las acciones sobre un pedido incluyen un `requestId` y la `expectedVersion` que el actor ha leído. Si otro actor ya lo ha modificado, el cliente recibe un conflicto y debe consultar de nuevo el detalle. El historial conserva quién ejecutó cada acción y cuándo.

### Autenticación, permisos y errores

Las interfaces guardan el JWT de acceso en memoria. La sesión de navegador usa la cookie `luxury_session` (`HttpOnly`, `SameSite=Strict`) para renovar el acceso; el cierre de sesión la revoca en el servidor. Las llamadas a `/auth/session/**` requieren `X-Session-Request: 1`. Para Swagger y clientes HTTP está disponible el acceso con `POST /auth/login` y `Authorization: Bearer <token>`.

El backend comprueba el rol y el ámbito de cada pedido: la cuenta que lo hizo, el restaurante del empleado o el repartidor asignado. Los errores de negocio se devuelven como `ProblemDetail`, con códigos como `order.quote-changed` y `cart.changed` para distinguir el motivo de un mismo estado HTTP.

## Infraestructura y montaje

### Configuración

| Variable / ajuste | Uso |
| --- | --- |
| `JWT_SECRET` | Secreto de firma que necesita la API. Arranca con una clave local generada con `openssl rand -hex 32`. |
| `SPRING_PROFILES_ACTIVE=demo` | Arranca el backend en loopback, carga el catálogo ficticio y habilita el pago simulado. |
| `SERVER_ADDRESS` / `SERVER_PORT` | Dirección de escucha y puerto HTTP del backend. Los ejemplos usan `127.0.0.1:8080`. |
| `APP_WEB_ORIGIN` / `APP_CUSTOMER_WEB_ORIGIN` | Orígenes web admitidos para la sesión con cookie. Por defecto, `http://localhost:4200` y `http://localhost:4300`. |
| `APP_AUTH_COOKIE_SECURE` | Controla el atributo `Secure` de la cookie de sesión. El valor predeterminado es `true`; el perfil `demo` lo desactiva para HTTP local. |
| `APP_ORDERS_SIMULATED_PAYMENT` | Habilita la confirmación simulada. Está desactivada por defecto y activada en `demo`. |
| [`app-config.ts`](luxurydelivery-frontend/src/app/core/config/app-config.ts) | URL que consume el panel durante el desarrollo y la compilación (`http://localhost:8080` por defecto). |
| `DB_URL` / `DB_USER` / `DB_PASSWORD` | Conexión del perfil `postgres`. Flyway migra `delivery` y Hibernate valida el esquema. |
| `CUSTOMER_API_PROXY_TARGET` | Destino del [proxy local de la app cliente](luxurydelivery-customer-app/proxy.conf.cjs). Por defecto, `http://127.0.0.1:8080`. |
| `CUSTOMER_API_BASE_URL` | Valor de compilación de la app cliente para una API publicada. Si se omite, la app usa `/api` en el mismo origen. |

`default` usa `jdbc:h2:mem:testdb`; `demo`, `jdbc:h2:mem:luxurydelivery_demo`. Los dos perfiles H2 pierden los cambios al detener la API. Para conservarlos, usa el [perfil PostgreSQL/PostGIS](luxurydelivery/README.md), que no carga las cuentas ni el catálogo ficticios. Los archivos de `luxurydelivery/db/` no intervienen en el arranque por defecto.

### Artefactos de compilación

| Componente | Comando en su directorio | Salida |
| --- | --- | --- |
| API | `./mvnw clean verify` | `target/luxurydelivery-0.0.1-SNAPSHOT.jar` e informe de cobertura. |
| Panel | `npm run build` | `dist/luxurydelivery-frontend/browser/` |
| App cliente | `npm run build` | `dist/luxurydelivery-customer-app/browser/` |

El JAR puede ejecutarse con `java -jar target/luxurydelivery-0.0.1-SNAPSHOT.jar` desde `luxurydelivery/`, con las mismas variables de entorno que en desarrollo. Al servir las aplicaciones web, configura la redirección de rutas de la SPA a `index.html`. Si la app cliente se publica con `/api`, el proxy web debe quitar ese prefijo al reenviar y reescribir la ruta de la cookie de sesión igual que el proxy de desarrollo.

<details>
<summary>Preparar Android o iOS con Capacitor</summary>

Sigue la guía del [cliente](luxurydelivery-customer-app/README.md#preparar-android-o-ios) para generar el proyecto con el origen HTTPS de la API, o la guía de [reparto](luxurydelivery-rider-app/README.md#preparar-android-e-ios) para preparar su proyecto con un ID de aplicación distinto. Android se abre con Android Studio; iOS requiere Xcode en macOS.

</details>

> [!IMPORTANT]
> El [entorno de contenedores](deploy/README.md) permite ensayar en local con H2 o PostgreSQL. Staging requiere provisionar HTTPS, orígenes permitidos y cuentas de prueba; el pago real todavía no está habilitado.

## Documentación de la API

[Swagger UI](http://localhost:8080/swagger-ui/index.html) permite consultar y ejecutar las operaciones de la API en local. El [documento OpenAPI en JSON](http://localhost:8080/api-docs) ofrece el contrato para clientes y herramientas. En Java, los `*ControllerSwagger` complementan las anotaciones de los controladores.

| Área | Rutas principales |
| --- | --- |
| Catálogo público | `GET /catalog/nearby?postalCode=41001` |
| Autenticación | `POST /auth/login`, `POST /auth/client-registration`, `POST /auth/refresh-token` |
| Identidad y permisos | `GET /api/v1/me` con Bearer. Devuelve los [roles y ámbitos efectivos](luxurydelivery/auth-01.md). |
| Sesión web | `POST /auth/session/login`, `/auth/session/customer/login`, `/auth/session/refresh`, `/auth/session/logout` |
| Gestión de catálogo | `/admin/catalog/{section}/{id}` y recursos `/product`, `/food`, `/drink`, `/category`, `/allergen`, `/type` y `/restaurant`. |
| Carrito | `GET /cart`, `POST /cart/items`, `PUT /cart/items/{id}`, `DELETE /cart?revision=…` |
| Compra | `POST /orders/quote`, `POST /orders`, `POST /orders/from-cart` |
| Seguimiento | `GET /orders`, `GET /orders/{id}`, `GET /orders/{id}/orderline`, `POST /orders/{id}/actions` |
| Despacho | `GET /orders/riders`, `GET` y `PUT /orders/restaurants/{id}/delivery-settings` |

<details>
<summary>Recorrer un pedido de demostración en Swagger</summary>

1. Ejecuta `POST /auth/login` como `demo.catalogo` con la contraseña de demo. Copia el campo `token` de la respuesta en **Authorize**.
2. Envía esta cesta a `POST /orders/quote`:

   ```json
   {
     "restaurantId": 101,
     "items": [{ "productId": 101, "quantity": 2 }],
     "deliveryAddress": {
       "street": "Calle de prueba 12, 2.º A",
       "city": "Sevilla",
       "postalCode": "41001"
     }
   }
   ```

3. En `POST /orders`, envía `cart` con la misma cesta, `quoteKey` con el valor devuelto y `requestId` con un UUID nuevo. El primer envío devuelve `201 Created`; al repetir exactamente la petición devuelve `200 OK` con el pedido existente. Si partes de `GET /cart`, confirma con `POST /orders/from-cart` y usa como `requestId` la `revision` que acabas de cotizar.
4. Cambia el token según el rol. Usa `POST /orders/{id}/actions` con `action`, un `requestId` nuevo por acción y `expectedVersion` tomada de la última respuesta. Recorre `ACCEPT` (cocina), `ASSIGN` con `riderId` (administración), `ACKNOWLEDGE_ASSIGNMENT` (reparto), `MARK_READY` (cocina) y `PICK_UP` / `DELIVER` (reparto).
5. Si recibes `409` por una versión obsoleta, consulta `GET /orders/{id}` y revisa `availableActions`. Las acciones de rechazo, cancelación, desasignación, incidencia, entrega fallida y retraso requieren `reason`. Para `DELAY`, incluye también `delayMinutes`.

También puedes usar los pedidos ya cargados (`201`–`209`): `201` superó el plazo de aceptación; `203` está listo para `demo.reparto.2`; `207` tiene una incidencia en ruta y `208` espera el reembolso. El listado de pedidos admite `page`, `size` y un filtro `state`.

</details>

## Pruebas y cobertura

El [workflow de CI](.github/workflows/ci.yml) verifica las suites en cada `push` y `pull_request`, con las versiones fijadas en la raíz. Las pruebas de la API incluyen sus datos ficticios y su configuración de firma; CI levanta un PostGIS desechable y no necesita un `JWT_SECRET` externo.

| Módulo | Comandos desde el módulo | Qué comprueba |
| --- | --- | --- |
| API | `./mvnw test` o `./mvnw clean verify` | JUnit 5 y MockMvc: sesiones y permisos, catálogo, horario de reparto y ciclo de pedidos, incluidos reintentos y cambios de versión. |
| Panel | `npm ci`, `npm run build`, `npm test -- --watch=false --browsers=ChromeHeadless` | Compilación y pruebas de la demo de operaciones. El recorrido en navegador se prueba desde `qa/`. |
| App cliente | `npm ci`, `npm run build`, `npm test -- --watch=false`, `npm run test:native` | Compilación, compra, sesión y configuración del empaquetado. |
| App de reparto | `npm ci`, `npm run build`, `npm test` | Compilación y control de acceso y sesión de la demo. |

`npm run build` usa la configuración de producción y muestra los presupuestos en la salida de Angular. Medición local de la base (`17 de diciembre de 2026`):

| Bundle inicial (sin compresión) | Tamaño | Aviso a partir de | Límite de error |
| --- | ---: | ---: | ---: |
| Panel | 447,56 kB | 500 kB | 1 MB |
| App cliente | 668,93 kB (+18,93 kB sobre el aviso) | 650 kB | 1 MB |

Los umbrales viven en [`angular.json` del panel](luxurydelivery-frontend/angular.json) y [`angular.json` de la app cliente](luxurydelivery-customer-app/angular.json). Si se supera el límite de error, falla el build.

### Última medición del backend

Medición del **17 de diciembre de 2026** en `d65ff25`, con PostgreSQL/PostGIS, Kafka local y Stripe simulado: **193 pruebas aprobadas**, sin fallos ni omisiones.

| Métrica JaCoCo | Cubiertas / totales | Cobertura |
| --- | ---: | ---: |
| Instrucciones | 17 622 / 19 605 | 89,9 % |
| Líneas | 2 957 / 3 409 | 86,7 % |
| Ramas | 1 206 / 1 557 | 77,5 % |

El informe se genera localmente en `luxurydelivery/target/site/jacoco/index.html` y `luxurydelivery/target/site/jacoco/jacoco.xml`. Los porcentajes corresponden solo al código Java y representan esa ejecución; `verify` genera el informe sin imponer un umbral de cobertura.

Las [pruebas locales de QA](qa/README.md) recorren el panel y la compra simulada en navegador, además de verificar por HTTP la aceptación en cocina, la asignación, la entrega y el reembolso. La CI comprueba también los [contratos objetivo y sus fixtures](contracts/README.md) y ejecuta las [pruebas de Stripe simulado](sandbox/pay-01/README.md).

## Referencias del repositorio

- [Guía de la app cliente](luxurydelivery-customer-app/README.md): arranque, proxy de desarrollo y Capacitor.
- [Configuración común](luxurydelivery/src/main/resources/application.properties) y [perfil `demo`](luxurydelivery/src/main/resources/application-demo.properties): puertos, datos y comportamiento de la API.
- [Datos base](luxurydelivery/src/main/resources/import.sql) y [datos ficticios](luxurydelivery/src/main/resources/demo-data.sql): amplía el catálogo de demostración en el segundo archivo.
- [Eventos de pedido](luxurydelivery/README.events.md): contrato Kafka, outbox/inbox y prueba con un broker local.
- [`AGENTS.md`](AGENTS.md): dónde implementar cambios, qué contratos revisar y qué verificaciones ejecutar. Para trabajar con OpenCode, abre la sesión desde la raíz con `opencode`.
