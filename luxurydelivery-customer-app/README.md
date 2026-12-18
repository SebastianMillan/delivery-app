# Luxury Delivery · Cliente

App de cliente con Ionic, Angular, Capacitor y Tailwind CSS. En **Explorar** puedes consultar restaurantes y cartas por código postal como invitado. Una cuenta de cliente permite usar el carrito, confirmar un pedido con pago simulado y consultar su estado en **Mis pedidos**.

## Probar en el navegador

1. Arranca el [backend común con el perfil `demo`](../readme.md#catálogo-de-demostración).
2. Desde `luxurydelivery-customer-app/`, con Node.js 24.15 o posterior de la rama 24:

   ```bash
   npm ci
   npm start
   ```

Abre [localhost:4300](http://localhost:4300) e introduce `41001` (Sevilla, cinco tipos de cocina) o `11001` (Cádiz). La app recuerda el último código postal consultado. Las fotos del catálogo `demo` son ilustrativas y proceden de [Unsplash](https://unsplash.com/license).

Para probar la compra usa la cuenta `demo.catalogo` de la [guía principal](../readme.md#cuentas-del-entorno-demo). Añade un producto desde la carta, revisa el total con tu dirección de prueba y confirma el pedido simulado.

El proxy de desarrollo envía `/api` a `127.0.0.1:8080`; si el backend escucha en otro puerto, arranca la app con `CUSTOMER_API_PROXY_TARGET=http://127.0.0.1:18080 npm start`.

## Probar la nueva compra con fixtures (`CLI-02`)

Desde este módulo, ejecuta `npm start -- --configuration checkout-mock` y abre
[localhost:4300/demo/compra](http://localhost:4300/demo/compra). El recorrido usa
[BASE-03](../contracts/README.md) y funciona sin iniciar sesión ni conectar un proveedor de pago.
La ruta solo se incluye al activar esta configuración.

1. Revisa el desglose de **24,30 €** y la ventana de entrega. En **Controles de la demo**, elige
   **La dirección queda fuera de cobertura** y pulsa **Continuar al pago simulado**. Se conserva
   la cesta y desaparece la acción de pago. Restablece las condiciones originales y pulsa
   **Volver a consultar cobertura**. Luego elige **Sube la tarifa de envío** y pulsa **Continuar
   al pago simulado**. El nuevo total de **25,80 €** exige aceptación antes de iniciar el pago.
2. Continúa al pago y recarga la misma pestaña: debe conservarse el identificador del intento en
   **Pago pendiente de verificación**. En **Controles de la demo**, simula la confirmación del
   proveedor y pulsa **Consultar estado**, o recarga otra vez. Verás **Pago verificado** y el pedido
   `201`.
3. En una pestaña nueva, marca **Simular un pago confirmado fuera de plazo** antes de continuar.
   Tras simular la confirmación y consultar, el intento muestra **Reembolso pendiente** sin pedido.
   No se puede iniciar otro pago desde ese intento.

## Probar la compra por HTTP (`CLI-02`, opt-in)

Arranca el backend local con `postgres,geo-sandbox` según [GEO-01](../luxurydelivery/geo-01.md).
Si usas HTTP en loopback, arráncalo con `APP_AUTH_COOKIE_SECURE=false` para recuperar la sesión.
Usa una base desechable y una cuenta ficticia `CLIENT`. La sede y el producto de prueba deben
estar disponibles desde el catálogo actual por código postal; configura también el horario, la
zona de GEO-01 y el mínimo de reparto de esa sede para la cotización precisa. Para este recorrido,
deja `stripe-sandbox` desactivado.

```bash
CUSTOMER_API_PROXY_TARGET=http://127.0.0.1:8080 npm start -- --configuration checkout-v1 --host 127.0.0.1
```

1. Añade un producto de prueba, abre **Carrito** y pulsa **Cotizar o recuperar intento v1**.
   También puedes abrir [la ruta directamente](http://localhost:4300/carrito/compra-v1) e iniciar
   sesión con la cuenta de pruebas. Esta configuración tiene su propia salida de build.
2. Selecciona una dirección sintética y pulsa **Verificar y cotizar**. La app lee la revisión de
   `/cart`, manda solo la fixture a GEO y usa el `addressId` devuelto para cotizar. Prueba **Fuera
   de la zona** para comprobar que la cesta se conserva, o **Dirección ambigua** para elegir un
   candidato. Si cambia la tarifa, vuelve a cotizar y revisa el nuevo total antes de iniciar.
3. Pulsa **Iniciar intento** dos veces. Verás un único identificador con **Pago pendiente de
   verificación**. Cierra y vuelve a abrir la ruta en el mismo navegador y con la misma cuenta:
   la app reconsulta el intento. Si se perdió la respuesta del POST, **Recuperar intento** vuelve
   a enviar el mismo cuerpo y la misma clave. El almacenamiento local conserva un intento activo
   por cuenta y API; no incluye datos de dirección, credenciales ni enlaces de pago.
4. Sin proveedor, tras el límite de pago pulsa **Consultar estado** para ver que el intento
   caducó. La pantalla solo confirma un pedido si el GET devuelve `COMPLETED` con `orderId`.
   Abandonar o cancelar en el navegador no cambia el estado por sí solo: v1 no expone una
   cancelación del intento. La apertura de Checkout alojado, SCA y retorno nativo quedan pendientes.

Si la API devuelve un cargo fuera de plazo, cambia la cesta y pulsa **Revisar cesta para otra
compra**. La app conserva el cargo en **Reembolsos por pagos fuera de plazo**, donde puedes
reconsultarlo incluso mientras recuperas un intento nuevo. Esta sección solo muestra cargos
tardíos guardados en ese navegador para la cuenta y API actuales. Las referencias guardadas antes
de añadir la revisión solo contienen el ID: en esos casos, la API impide repetir la misma
revisión con `checkout.revision-in-use`.

Comprueba los tres builds y las pruebas Angular sin conectar Stripe:

```bash
npm run build
npm run build -- --configuration checkout-mock
npm run build -- --configuration checkout-v1
npm test -- --watch=false
```

La prueba local con Chromium móvil y PostgreSQL/PostGIS verificó la entrada desde el carrito,
el cambio de tarifa de 16,50 € a 17,25 €, un solo POST al pulsar dos veces y la recuperación
del mismo intento tras perder la respuesta del POST (`201`, luego `200`). La otra cuenta recibió
`404`. Al adelantar el vencimiento en la base desechable y reconsultar, la API devolvió `EXPIRED`
sin crear ningún pedido. Las pruebas HTTP simuladas cubren la confirmación y el cargo tardío.

## Consultar el PIN de recepción (`CLI-03`, opt-in)

Arranca la app con `checkout-v1` y el backend con [DSP-02](../luxurydelivery/dispatch-02.md).
Como cliente titular, abre el pedido desde **Mi perfil** o desde **Ver pedido** en la compra
confirmada. Cuando reparto confirme la recogida, pulsa **Actualizar estado** y **Ver PIN**.
Comparte el código con el rider al recibir el pedido. La app retira el código cuando sales
del detalle, vence el plazo o el servidor confirma la entrega.

## Consultar avisos de pedidos (`CLI-03`, opt-in)

Con `checkout-v1` y la [API de avisos activa](../luxurydelivery/msg-01.md), abre
**Mi perfil → Avisos de pedidos**. Desde ahí puedes recargar, cambiar de página
o abrir el detalle de un pedido. La bandeja recupera avisos del servidor y no
necesita notificaciones push.

## Escribir al repartidor (`CLI-03`, opt-in)

Con `checkout-v1` y el [chat MSG-03 activo](../contracts/README.md#chat-por-asignación-msg-03),
abre **Chat con el repartidor** desde el detalle de tu pedido. **Consultar mensajes**
recupera las respuestas. Si no se confirma un envío, **Reintentar envío** reenvía
el mismo mensaje. El chat solo está disponible mientras la asignación esté vigente.

## Preparar Android o iOS

Desde este módulo, instala con `npm ci` para usar la versión de Capacitor del lockfile. Sustituye el dominio de ejemplo por el de staging, con un certificado válido para el dispositivo. La URL puede incluir el prefijo que exponga el proxy (p. ej. `/api`); el backend actual sirve `/catalog`, `/cart` y `/auth/session` sin ese prefijo.

```bash
CUSTOMER_API_BASE_URL=https://api.staging.example.com npm run native:sync -- android
CUSTOMER_API_BASE_URL=https://api.staging.example.com npm run native:sync -- ios
```

Cada comando compila un bundle de producción en `dist/native/browser`, crea el proyecto con `cap add` la primera vez y ejecuta `cap sync` si ya existe. Vuelve a ejecutar el comando al cambiar código o entorno. Ejecuta las dos plataformas en secuencia si usas el mismo árbol. El build web normal sigue usando `/api`; Capacitor lee la salida nativa separada. No uses `server.url` ni habilites tráfico HTTP en el paquete. La URL queda visible en el bundle: usa solo configuración pública.

El identificador en ambas plataformas es `com.deliverysl.luxurydelivery.customer`. En este corte, `android/` e `ios/` son copias locales regenerables: si un corte posterior añade código o ajustes nativos, habrá que versionar esos archivos fuente. Conserva fuera del repo los almacenes de claves, certificados privados y perfiles de aprovisionamiento.

Para compilar e instalar, usa Android Studio con el SDK API 37 y JDK compatible con el Gradle del proyecto, o macOS con Xcode 27+ y Swift Package Manager. Abre el proyecto con `npx cap open android` o `npx cap open ios`. Generar y copiar el bundle con la CLI no compila ni instala un binario.

### Integración posterior en staging (`BASE-04` y `AUTH-02`)

- **API:** configura TLS y orígenes CORS explícitos para el tráfico de las WebViews (Capacitor usa `https://localhost` en Android y `capacitor://localhost` en iOS por defecto; comprueba el `Origin` real en dispositivo). Verifica los preflights y `Authorization` en las rutas protegidas. La sesión web actual usa una cookie `HttpOnly`, `SameSite=Strict`; permitir CORS no habilita su renovación entre sitios. La sesión móvil queda pendiente de `AUTH-02`.
- **Callbacks:** registra en Google la URL HTTPS exacta de retorno al broker Keycloak. Para Keycloak configura un cliente público propio de esta app y una URL HTTPS exacta de retorno a la app, separada de pagos y notificaciones. El flujo previsto abre el navegador del sistema y usa Authorization Code + PKCE `S256`, sin secreto de cliente.
- **Asociación y pruebas:** Android requiere App Links y `/.well-known/assetlinks.json` con el ID de la app y la huella de la firma de prueba. iOS requiere Associated Domains y `apple-app-site-association` con el Team ID y el bundle ID. Si se usa AppAuth con retorno HTTPS en iOS, verifica también `webcredentials` y el mínimo iOS 17.4 para ese retorno. Con el dominio y una build interna firmada, prueba instalación, arranque en frío y en caliente, retorno en web, cancelación, callback inválido, expiración, renovación y cierre de sesión; verifica que el catálogo sigue disponible como invitado.

## Verificación

```bash
npm run build
npm test -- --watch=false
npm run test:native
```
