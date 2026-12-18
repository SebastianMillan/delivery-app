# Verificación local del circuito de pedidos

Arranca la API con la [configuración demo](../readme.md#catálogo-de-demostración).
Desde la raíz, con el Node del repositorio:

```bash
node qa/demo-order.mjs
# O, si la API demo escucha en otro puerto:
node qa/demo-order.mjs http://127.0.0.1:18080
```

El guion usa el backend real por HTTP y el pago simulado de `demo`. Crea dos
pedidos nuevos por ejecución y deja evidencia con los IDs y fases alcanzadas.
No requiere instalaciones adicionales, cuentas externas ni credenciales reales.

| Etapa | Qué comprueba |
| --- | --- |
| Compra | Cotización en EUR, zona no cubierta, reintento sin duplicado y visibilidad por cliente. |
| Operación | Permisos de cocina en `/api/v1/me`, detalle sin dirección y rechazo de edición obsoleta. |
| Reparto | Reasignación con revocación del rider anterior, rechazo de recogida prematura, entrega y reintento. |
| Reembolso | Cancelación tras captura simulada y lectura del estado final por el cliente. |

## Verificación en navegador

Arranca además el [panel web y la app cliente](../readme.md#catálogo-de-demostración)
en sus puertos de desarrollo. Después, desde `qa/`:

```bash
npm ci
npx playwright install chromium
npm test
```

Chromium comprueba que el panel exige sesión y puede restaurarla y cerrarla.
Con `demo.carta`, crea un borrador, lo publica y lo retira de la carta pública
al marcarlo agotado.
En un viewport móvil, recorre la carta, el acceso, la cesta, la compra
simulada y la recuperación del pedido al recargar. Usa un backend demo recién
arrancado para empezar con la cesta vacía; la prueba confirma un pedido nuevo.

Los pedidos usan la API heredada y la comprobación de identidad usa
`/api/v1/me`. Para el piloto se ejecuta además el
[guion de aceptación móvil](mobile-acceptance.md) con proveedores de prueba
y dispositivos Android e iOS.

## Probar la bandeja de cocina v1

Con el backend `demo` en `127.0.0.1:8080`, ejecuta desde
`luxurydelivery-frontend/`:

```bash
npm start -- --configuration operations-kitchen
```

En la app cliente, confirma un pedido simulado de Bruma de Luna con
`demo.catalogo`. Abre [la bandeja de cocina](http://localhost:4200/operations/kitchen)
con `demo.cocina`: selecciona el pedido, acéptalo y márcalo listo. Para comprobar
el rechazo, crea otro pedido e indica el motivo al rechazarlo. Si dos sesiones
editan la misma versión, la segunda debe recargar el detalle antes de actuar.
La demo con mocks se inicia aparte con `npm start -- --configuration operations-demo`.

## Probar despacho, recogida y entrega con PIN

Arranca la [API de DSP-02](../luxurydelivery/dispatch-02.md) con una base de pruebas
PostgreSQL/PostGIS, cuentas sintéticas y un pedido activo. Usa la configuración
`operations-kitchen` del panel para abrir también
[Despacho](http://localhost:4200/operations/dispatch). Inicia sesión con una cuenta
con `dispatch:write` en la sede del pedido.

1. Con la [app de reparto en modo `dispatch`](../luxurydelivery-rider-app/README.md),
   marca al rider disponible en la sede.
2. En **Despacho**, abre el pedido, elige el rider y envía la oferta. La oferta
   debe aparecer en el historial y en la bandeja del rider.
3. En reparto, acepta la oferta. Cuando cocina marque el pedido listo, actualiza
   el encargo y confirma la recogida.
4. En la [app cliente con `checkout-v1`](../luxurydelivery-customer-app/README.md#consultar-el-pin-de-recepción-cli-03-opt-in),
   abre el mismo pedido con la cuenta titular y consulta el PIN. Con ese PIN,
   confirma la entrega en reparto. Al actualizar, el cliente ve **Entregado**
   y ya no puede consultar el PIN.

### Ejecutar el mismo recorrido con Chromium (QA-01)

Usa una base desechable y arranca la API de DSP-02 en `127.0.0.1:8080`
con `APP_ORDERS_SIMULATED_PAYMENT=true` y `APP_AUTH_COOKIE_SECURE=false` para el
ensayo local por HTTP. Con Flyway ya aplicado, importa la fixture en esa misma
base. Arranca el panel en `localhost:4200`, el cliente en `localhost:4300` y
reparto en `127.0.0.1:4400` con las variantes indicadas arriba. Desde la raíz:

```bash
npm --prefix qa ci
# Si Chromium aún no está instalado: (cd qa && npx playwright install chromium)
psql -v ON_ERROR_STOP=1 "$H1_DATABASE_URL" -f qa/h1-fixture.sql
node qa/h1-browser.mjs
```

`H1_DATABASE_URL` es la URL de PostgreSQL para `psql` (`postgresql://…`, sin
`jdbc:`). Importa justo antes de ejecutar: el pedido de prueba tiene diez minutos
para la aceptación. Usa una base nueva por ejecución, ya que el guion completa
ese pedido. Verifica una oferta perdedora, el aislamiento de cuentas y la
recuperación del mismo comando si la respuesta de entrega se pierde.
