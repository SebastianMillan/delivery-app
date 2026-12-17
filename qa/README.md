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

Este caso es la referencia de la API anterior a `/api/v1`. Para aceptar el
piloto se necesita además recorrer las pantallas, acreditar el PIN y las
integraciones en sus entornos de prueba, y comprobar en Android e iOS los
retornos con la app abierta y cerrada, permisos, pérdida de red y reanudación.
