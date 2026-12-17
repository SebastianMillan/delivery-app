# PAY-01 · Checkout y política de cobro

¿Puede volver el cliente sin confirmar el pago, y puede cerrarse un intento vencido aunque Stripe llegue a cobrar? El prototipo ejecuta esos recorridos con un proveedor simulado. Vive fuera de los módulos de Luxury Delivery, conserva un solo intento en memoria y no usa red, SDK, credenciales ni datos de tarjeta.

## Guion reproducible local

Desde la raíz, con Node 24 (la línea de `.nvmrc`):

```bash
node --test --test-reporter=spec sandbox/pay-01/checkout.test.mjs
```

El guion usa un importe ficticio de **10,90 EUR** y un reloj controlado en segundos. Cada escenario comprueba el estado leído por el cliente (`status`, `paymentStatus`, `refundStatus`, `orderId`):

| Acción simulada | Resultado esperado |
| --- | --- |
| La tarjeta requiere SCA; el proveedor pasa a capturado y el navegador vuelve antes del webhook | El retorno solo lee `PENDING_PAYMENT`; cuando llega el aviso y se verifica el estado del proveedor, queda `COMPLETED / CAPTURED` con un pedido. Reentregar avisos, incluso fuera de orden, conserva ese pedido. |
| Se cierra la app y no llega el aviso de pago | La conciliación recupera una captura en plazo. Al volver, el cliente consulta el mismo intento. |
| Llega un aviso de modo real, de otra cuenta o de otra sesión; la lectura canónica tiene otra referencia, importe o moneda | Sigue pendiente. Solo conciliar el intento correcto puede confirmarlo. |
| Se abandona Checkout y Stripe expira la sesión sin cobrar | `EXPIRED` sin pedido y sin reembolso. |
| Se verifica un cargo justo al vencer el plazo de servicio, con o sin vencimiento local procesado | `CLOSED_UNFULFILLED / CAPTURED`, sin pedido. La devolución queda pendiente; duplicar el aviso o el envío conserva un solo reembolso por 1090 céntimos. La lectura canónica lo cambia a `REFUNDED` cuando tiene éxito. |
| Falla el reembolso y falta su aviso | La conciliación recupera el fallo; el checkout muestra `FAILED` en el estado de devolución, aunque no haya pedido. Mantiene el cargo y el caso para soporte. |

### Eventos y conciliación para PAY-02/03

| Señal Stripe | Comprobación y efecto previsto |
| --- | --- |
| `success_url` o `cancel_url`; cierre de Checkout o de la app | Volver a consultar el intento autenticado. La URL, la identificación de sesión y el cierre no confirman, cancelan ni expiran un pago. Si sigue pendiente, mostrar «Estamos verificando tu pago». |
| `checkout.session.completed` | La notificación dispara una consulta en la cuenta y entorno del intento. Comprobar sesión, referencia de checkout, PaymentIntent, moneda e importe congelados; exigir `payment_status=paid`, PaymentIntent `succeeded` y cargo por el total. En plazo, crear el pedido una vez. Fuera de plazo, guardar cargo e intención de reembolso sin crear pedido. |
| `checkout.session.expired` o vencimiento interno | Consultar la sesión. Si se vence internamente y sigue `open`, solicitar su expiración; si ya está pagada, conciliar el cargo. Stripe solo permite expirar sesiones `open` y su `expires_at` admite entre 30 minutos y 24 horas desde la creación. El plazo local es independiente. Antes de permitir pagar otra vez, conciliar la sesión anterior y descartar que siga siendo cobrable o haya cobrado. |
| `refund.created`, `refund.updated`, `refund.failed` | Consultar el reembolso canónico, cruzarlo con cargo, moneda e importe y proyectar su estado. `pending` sigue pendiente, `succeeded` confirma la devolución y `failed` abre discrepancia para soporte. Si Stripe requiere acción o el resultado es incierto, escalar a soporte y conciliar antes de reintentar. |
| Webhook duplicado, pérdida de respuesta o webhook ausente | Verificar firma sobre el cuerpo original y persistir antes de responder. Deduplicar por cuenta/evento y por efecto de negocio (sesión, cargo, pedido o reembolso). Consultar Stripe por identificadores persistidos y conservar la misma clave por operación; si se perdió la respuesta, conciliar antes de crear otra sesión o repetir un reembolso. |

El guion local comprueba las transiciones con eventos ya entregados al prototipo y lecturas simuladas. El almacenamiento, la verificación de firma, la concurrencia entre procesos y la idempotencia tras reinicios corresponden a PAY-02/03. Referencias: [Checkout y webhooks](https://docs.stripe.com/checkout/fulfillment), [expiración](https://docs.stripe.com/api/checkout/sessions/expire), [reembolsos](https://docs.stripe.com/refunds) e [idempotencia](https://docs.stripe.com/api/idempotent_requests).

## Política provisional del piloto

| Tema | Propuesta para el piloto | Aprobación que bloquea la activación |
| --- | --- | --- |
| Vendedor legal y zona | Un vendedor autorizado, una zona y un restaurante por compra. El vendedor aparece en Checkout y asume la venta. | Titular del piloto: confirmar entidad legal, zona, horario, descriptor, atención al cliente y responsables de reembolsos y disputas. |
| Precio, impuestos y comisiones | EUR; importe en céntimos calculado en el servidor, con desglose de productos, entrega e impuestos confirmado antes de abrir Checkout. Sin comisión ni liquidación de terceros en el prototipo. | Vendedor y responsable fiscal/financiero: aprobar IVA y redondeo por concepto, factura y emisor, tarifas, comisiones y quién asume los costes de pago y devolución. |
| Pago y ventana de servicio | Checkout alojado en navegador del sistema, solo tarjeta y captura automática. Probar **10 minutos** desde la apertura del intento como ventana local provisional, distinta de la vigencia de la cotización, la expiración de Stripe y el plazo de aceptación de cocina. Una captura verificada al vencer la ventana o más tarde no se sirve, aunque el proveedor haya capturado antes. | Titular y operaciones: aprobar la ventana, el criterio conservador de verificación y el plazo de aceptación de cocina. Equipo técnico: completar PAY-02 y verificar la vuelta en dispositivos reales. |
| Cancelación y reembolso | Devolución total para cargo tardío, rechazo de cocina o vencimiento de su aceptación tras el cobro. Cerrar el intento sin devolución si se verifica que no hubo cargo. El cliente no tramita devoluciones directas; soporte autorizado decide cancelación voluntaria, entrega fallida y excepciones con motivo y auditoría. Sin parciales en el piloto salvo caso imprescindible aprobado. | Titular y soporte/finanzas: aprobar motivos, autoridad y excepciones, definir si alguna exige parcial y aprobar atención de fallos o discrepancias. PAY-03 debe validar reembolso y conciliación. |
| Vendedores independientes | Candidato: Stripe Connect con *direct charges* por restaurante, que sería el vendedor si el modelo legal se confirma. Guardar la cuenta conectada por intento; cobros, reembolsos y conciliación por cuenta. Acordar la devolución de la comisión de plataforma y tratar el pago a riders por separado. | Antes de activar marketplace: titular, finanzas y Stripe confirman modelo de cobro, onboarding/capacidades, comisiones, responsabilidades de disputa, reembolso y liquidación. Completar MKT-01/02/03. |

**Quién ve qué:** el cliente consulta el estado de pago y devolución incluso sin `orderId`; distingue «pendiente», «confirmada» y «requiere ayuda», sin prometer fecha bancaria. Cocina solo recibe pedidos cuyo cobro se verificó en plazo; puede rechazar con motivo. La regla aprobada dispara devoluciones por cargo tardío, rechazo y vencimiento de aceptación. Soporte ve referencias, importe, motivo, estado y discrepancias y tramita las excepciones. El repartidor solo ve encargos asignados, sin información financiera.

## Verificación con Stripe test mode pendiente

Cuando haya una cuenta de pruebas autorizada y un receptor aislado de PAY-02/03, ejecutar estos casos antes de aceptar la integración:

1. Crear una Checkout Session `payment`, solo `card`, por el importe fijo de prueba. Configurar `success_url` HTTPS con `{CHECKOUT_SESSION_ID}`, `cancel_url` de retorno y enlaces verificados de iOS/Android con página web de respaldo. Completar un reto con una [tarjeta de prueba 3DS de Stripe](https://docs.stripe.com/testing#regulatory-cards), probar también un reto rechazado, y comprobar la vuelta con la app abierta y cerrada. Registrar el orden entre retorno, webhook y lectura autenticada; solo una captura verificada crea pedido.
2. Dejar una sesión distinta abierta, salir sin pagar y expirar la sesión en test mode. Comprobar que no hay cargo, pedido ni devolución. En otra sesión, dejar vencer el plazo **local** de prueba mientras la sesión Stripe sigue abierta, completar el pago y verificar cargo, intención de devolución y ausencia de pedido de cocina.
3. Tramitar la devolución total del cargo tardío en test mode. Reenviar desde el entorno de pruebas los eventos de sesión y devolución y repetir la conciliación; comprobar un único cargo y un único reembolso. Guardar como evidencia los estados observados, tiempos e identificadores de prueba, sin secretos ni datos de tarjeta.

Los seis casos automatizados aportan evidencia del **mock local**. Stripe test mode, SCA con el proveedor, retorno nativo y conciliación con Stripe siguen pendientes. Mantener el cobro real desactivado hasta completar PAY-02/03, superar la aceptación integrada y obtener las aprobaciones del piloto en REL-01.
