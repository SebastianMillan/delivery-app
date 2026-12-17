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

## Preparar Android o iOS

Para empaquetar la app, usa una URL HTTPS del backend que sea accesible desde el dispositivo. Sustituye `api.example.com` por ese origen. El build web sin `--define` espera un proxy `/api` en el mismo sitio.

```bash
npm run build -- --define 'CUSTOMER_API_BASE_URL="https://api.example.com"'
npx cap add android   # Primera vez, para Android
npx cap add ios       # Primera vez, para iOS
npx cap sync         # Después de cada build
```

Los proyectos nativos se generan con `cap add`. Ábrelos con `npx cap open android` en Android Studio o `npx cap open ios` en Xcode (macOS).

## Verificación

```bash
npm run build
npm test -- --watch=false
```
