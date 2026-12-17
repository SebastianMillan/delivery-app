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
| Operación | Cocina de la sede correcta, detalle sin dirección y rechazo de edición obsoleta. |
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
En un viewport móvil, recorre la carta, el acceso, la cesta, la compra
simulada y la recuperación del pedido al recargar. Usa un backend demo recién
arrancado para empezar con la cesta vacía; la prueba confirma un pedido nuevo.

Estos casos son la referencia de la API anterior a `/api/v1`. Para el piloto
se ejecuta además el [guion de aceptación móvil](mobile-acceptance.md) con
proveedores de prueba y dispositivos Android e iOS.
