# Luxury Delivery · Reparto

Base preparatoria de `RID-01` con Angular 22, Ionic 9 y Capacitor 9. La app de reparto tiene su propio identificador de Android y de iOS: `com.deliverysl.luxurydelivery.rider`. La app de cliente usa `com.deliverysl.luxurydelivery.customer`.

## Arrancar y verificar

Desde `luxurydelivery-rider-app/`, con Node.js 24.15 o posterior de la rama 24 y npm 12.2.1:

```bash
npm ci
npm run build
npm test
npm start
```

Abre [localhost:4400](http://localhost:4400). El arranque y el build normales muestran **Acceso aún no disponible**, también si entras por `/turno` o `/invitacion`. El build escribe en `dist/luxurydelivery-rider-app/browser`.

### Probar el acceso ficticio

Detén `npm start` si ocupa el puerto 4400. Habilita la demo explícitamente con:

```bash
npm run start:demo
```

1. Abre [localhost:4400/turno](http://localhost:4400/turno). Sin sesión, la app te lleva a la invitación.
2. Prueba `DEMO-BAJA` o un código desconocido: el turno sigue cerrado.
3. Usa `DEMO-ALBA`, comprueba que ves a **Alba Demo** y marca **Disponible para repartir**.
4. Cierra sesión, vuelve a `/turno` y entra con `DEMO-MATEO`. Solo se muestra **Mateo Demo** y su disponibilidad empieza desmarcada.
5. Recarga `/turno`: la sesión se pierde y vuelves a la invitación.

Los códigos son datos de prueba; no introduzcas invitaciones reales. La sesión y la disponibilidad viven en memoria y la demo funciona sin backend. `npm run build:demo` genera un artefacto web separado en `dist/luxurydelivery-rider-app-demo/browser`. La configuración de Capacitor apunta al artefacto normal.

### Probar ofertas de DSP-01 con la API local

1. Arranca la [API con `postgres,dispatch`](../luxurydelivery/dispatch-01.md) en `127.0.0.1:8080`, con una base de pruebas que tenga una sede activa, un pedido para despacho y una cuenta con `rider:operate` global. Obtén su `token` de `POST /auth/login` con las credenciales de esa cuenta.
2. Ejecuta `npm run start:dispatch` y abre [127.0.0.1:4400/turno](http://127.0.0.1:4400/turno). Introduce el Bearer de prueba, escribe el identificador de la sede y pulsa **Marcar disponible**.
3. Desde despacho, emite una oferta para la cuenta en esa sede. Pulsa **Actualizar ofertas**: el rider ve la referencia del pedido y su vencimiento. Pulsa **Aceptar pedido** para recibir la confirmación y el identificador de asignación, o **Rechazar pedido** para retirar la oferta. Si la oferta caduca o se asigna a otro rider antes de aceptar, la API devuelve `409` y se actualiza la bandeja.
4. Recarga el navegador y vuelve a entrar con el Bearer. La lista se recupera del servidor; la app no escribe disponibilidad al entrar. DSP-01 no ofrece una lectura de disponibilidad: el turno sigue persistido y la pantalla muestra su estado solo tras una modificación confirmada. Usa **Marcar no disponible** para terminar el turno antes de cerrar sesión.

Si se pierde la respuesta al aceptar, **Reintentar aceptación** reenvía el mismo comando v1, incluso si la oferta ya no aparece en la bandeja. Así la API puede devolver el recibo original. El intento se conserva en memoria durante la sesión de prueba.

El servidor de desarrollo reenvía `/api/v1` a la API de loopback mediante `proxy.dispatch.json`. `npm run build:dispatch` escribe un artefacto separado en `dist/luxurydelivery-rider-app-dispatch/browser`, que requiere el mismo enrutamiento de `/api/v1` cuando se sirve sin Angular CLI.

Verificación del corte: 29 pruebas Angular y builds normal, `demo` y `dispatch`. En Chromium a 390 px, con PostgreSQL 18.7/PostGIS desechable y dos riders sintéticos, el reintento recuperó el mismo `assignmentId` después de perder la respuesta y salir de pendientes. La base conservó una asignación y un único evento `ASSIGN`. El segundo rider y un intento sobre una oferta vencida recibieron `409`.

### Probar recogida y entrega con DSP-02

1. Añade el perfil [`delivery-proof`](../luxurydelivery/dispatch-02.md) a la API local. En la variante `dispatch`, **Mi encargo** se carga al entrar en el turno y al aceptar una oferta. Si cocina marca el pedido como listo, pulsa **Actualizar encargo** y luego **Confirmar recogida**.
2. Tras la recogida se muestra el destino. Pide al cliente el PIN de seis cifras y pulsa **Confirmar entrega**. Para una prueba local, obtén el código con `GET /api/v1/orders/{orderId}/delivery-pin` usando la sesión del cliente propietario.
3. Si no llega la confirmación, **Actualizar encargo** consulta el estado por ID y **Reintentar acción del encargo** reenvía el mismo comando. Al recargar el navegador se descarta el envío pendiente y debes entrar de nuevo; la pantalla recupera del servidor el encargo que siga activo.

### Probar el chat del encargo (RID-03)

1. Añade `assignment-chat` a los perfiles locales `postgres,dispatch,delivery-proof`. Entra con el Bearer de prueba y abre **Mi encargo → Abrir chat** cuando tengas una asignación activa.
2. Usa **Cargar más mensajes** para continuar por el hilo y **Actualizar mensajes** para consultar si han llegado otros. Desde la cuenta cliente titular puedes consultar o escribir en el mismo hilo según el [contrato MSG-03](../contracts/README.md#chat-por-asignación-msg-03).
3. Envía un mensaje de prueba. Si se corta la conexión antes de recibir la confirmación, **Reintentar envío** conserva el texto exacto y el mismo identificador. Al terminar el encargo, perder acceso al hilo o cerrar sesión, desaparece el chat anterior y se descarta el envío pendiente. Una asignación nueva abre su propio hilo.

## Preparar Android e iOS

Ejecuta `npm ci` y `npm run build` en este módulo antes de preparar cualquiera de las plataformas. Los directorios `android/` e `ios/` se generan localmente con la versión de Capacitor fijada en el lockfile.

### Android

Instala [Android Studio 2026.1.4 o posterior](https://capacitorjs.com/docs/getting-started/environment-setup#android-requirements) con el SDK Platform 37 y Platform Tools. Para el emulador o dispositivo de prueba, el SDK de la app requiere Android API 26 o posterior.

```bash
npx --no cap add android   # Solo la primera vez
npx --no cap sync android  # Tras cada nuevo build web
npx --no cap open android
```

En Android Studio, sincroniza Gradle y ejecuta la variante `debug` en un emulador o un dispositivo.

### iOS

En macOS, instala [Xcode 27 o posterior y sus herramientas de línea de comandos](https://capacitorjs.com/docs/getting-started/environment-setup#ios-requirements). Se usa Swift Package Manager, el valor por defecto de Capacitor 9; el proyecto generado tiene iOS 16 como objetivo mínimo.

```bash
npx --no cap add ios   # Solo la primera vez
npx --no cap sync ios  # Tras cada nuevo build web
npx --no cap open ios
```

En Xcode, selecciona el esquema `App` y ejecuta en un simulador. Para un iPhone físico, configura el equipo y la firma de desarrollo en Xcode.

La compilación web no valida la instalación nativa. El cliente HTTP generado de `BASE-03`, la sesión móvil de `AUTH-02`, el entorno HTTPS de `BASE-04` y la comprobación en dispositivos quedan para la integración de `RID-01`.
