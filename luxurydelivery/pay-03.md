# PAY-03 · Reembolso total en sandbox

El worker se activa con el mismo [sandbox Stripe y PostgreSQL de PAY-02](pay-02.md). Consume `REFUND_PENDING` de una captura verificada de V80 en dos casos: cargo tardío sin pedido y cancelación automática por vencimiento de cocina. El segundo se acredita mediante el cierre sin actor humano en el historial de ORD. Las cancelaciones manuales, el rechazo, las incidencias, los parciales y el soporte financiero quedan fuera de este corte.

## Envío, conciliación y estados

1. V95 registra una operación por checkout con su motivo y la clave persistente `checkout-refund:v1:<checkoutId>`. La cuenta, el cargo, el PaymentIntent, la moneda y el importe proceden de V80 y coinciden con la captura registrada por ORD. El lease de PostgreSQL se recupera al vencer. Las llamadas a Stripe ocurren fuera de las transacciones.
2. El SDK fijado en PAY-02 vuelve a verificar la cuenta y el cargo en modo de prueba. Si aún falta el ID del reembolso, lista por cargo antes de enviar o repetir el POST. Solo recupera una devolución que coincida con la metadata de la operación, el cargo, la moneda y el importe total. Si encuentra otro reembolso o un saldo ya devuelto sin referencia coincidente, conserva la operación pendiente para conciliación.
3. El primer posible envío y la clave se conservan aunque se pierda la respuesta. Dentro de 23 horas se puede repetir el POST exacto con la misma clave si la lista sigue vacía. Fuera de la ventana solo se consulta el proveedor; una ausencia en la lista no autoriza una nueva devolución. No se genera otra clave.
4. El POST y la lista sirven para recuperar el identificador. Solo la lectura canónica del reembolso cambia la proyección: `pending` y `requires_action` mantienen `REFUND_PENDING`; `succeeded` marca checkout y pedido, si existe, como `REFUNDED` y añade una entrada al historial del pedido. `failed` y `canceled` dejan `REFUND_FAILED` en el checkout; el estado legado del pedido queda en `REFUND_PENDING` porque sigue habiendo una devolución sin resolver. El resultado canónico se guarda antes de aplicar el puerto ORD; un reinicio puede repetir la proyección sin otra llamada a Stripe ni duplicar el historial.

`stripe_refund_history` conserva la solicitud, las reservas de envío, el vínculo con Stripe, los estados observados, las discrepancias y la proyección. El worker concilia por sondeo, sin incorporar eventos nuevos al webhook ni a Kafka. La migración V95 es aditiva y se debe coordinar con la integración de DSP V90; V80 no cambia.

## Verificación local

Con Java 21 y `DB_URL`, `DB_USER` y `DB_PASSWORD` para una base PostgreSQL/PostGIS aislada, desde `luxurydelivery/`:

```bash
./mvnw -Dpay02.postgres.tests=true -Dord01.postgres.tests=true \
  -Dtest=PostgresStripeCheckoutTests,PostgresCheckoutTests,StripeCheckoutAdapterTests,StripeSandboxConfigurationTests test
```

Los tests sustituyen el transporte HTTP del SDK. Cubren recuperación de un cargo tardío sin pedido, cierre de cocina, respuesta perdida, conciliación pendiente/fallida, workers concurrentes, reenvío dentro de la ventana, pausa fuera de ella y rechazo de reembolsos ajenos o parciales. La prueba con una cuenta autorizada de Stripe test mode queda pendiente.
