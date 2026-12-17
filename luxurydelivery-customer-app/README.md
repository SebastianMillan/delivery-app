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

La integración se valida más adelante con `CLI-01`, `CAT-03`, `GEO-01` y `PAY-02`.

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
