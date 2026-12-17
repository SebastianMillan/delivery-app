# PAY-02 · Stripe con persistencia en sandbox

`StripeCheckoutAdapter` implementa Checkout para la cuenta propia del piloto, en EUR y en modo de prueba. Usa [`com.stripe:stripe-java:34.2.0`](https://github.com/stripe/stripe-java/releases/tag/v34.2.0), cuyo [código fija la API `2026-11-18.endive`](https://github.com/stripe/stripe-java/blob/v34.2.0/src/main/java/com/stripe/ApiVersion.java). El mismo valor se exige en el webhook v1 y se comprueba en la cabecera de las peticiones generadas por el SDK. En esta versión `ui_mode=hosted_page` aloja Checkout en Stripe y `allowed_payment_method_types=[card]` limita los métodos elegibles a tarjeta.

El proceso durable y `POST /internal/payments/stripe/test-webhook` solo existen con `postgres` y `stripe-sandbox`, `delivery.payments.stripe.mode=test` y sin perfiles `prod` o `production`. Usar una base aislada. El adaptador requiere `delivery.payments.stripe.{api-key,webhook-secret,account-id,return-base-url}`: clave `sk_test_` o `rk_test_`, secreto del webhook de la misma cuenta en test y URL base HTTPS propia. Consultar `/v1/account` comprueba la cuenta de la clave antes de abrir o conciliar una sesión. Los webhooks de cuenta propia omiten `account`; se rechazan los de Connect, los de organización y los de modo real.

## Recorrido durable

1. `POST /api/v1/checkouts` reserva el intento vía `CheckoutPaymentPort.prepare` y encola en la misma transacción la referencia ORD y el snapshot monetario de servidor. El worker toma un lease PostgreSQL en plazo y fija `first_submitted_at` antes de llamar a Stripe fuera de la transacción de ORD. `client_reference_id` y la clave `checkout-session:v1:<checkoutId>` usan el UUID del intento, no la clave del cliente.
2. La sesión ligada se consulta por ID; el GET autenticado del propietario devuelve `paymentUrl` si aún se puede usar según el plazo local. Una creación incierta mantiene la reserva. Si todavía falta el ID, el reenvío de creación en plazo conserva clave, cuenta, snapshot, URLs y primera fecha. No se reenvía la creación tras `payBy` o 25 minutos del primer envío. Se fija también una caducidad de respaldo en Stripe, una hora después del primer envío.
3. El webhook verifica los bytes originales y `Stripe-Signature`. Para `checkout.session.completed` y `checkout.session.expired`, inserta en V80 las referencias autenticadas y deduplica por cuenta/evento antes de `204`. Otros eventos firmados se ignoran. El worker lee periódicamente el estado canónico y usa el inbox para recuperar una sesión si se perdió su ID; ni el aviso ni el retorno del navegador confirman un pago.
4. Al vencer `payBy`, el worker verifica la sesión conocida y, si está `open` y `unpaid`, solicita [expirarla](https://docs.stripe.com/api/checkout/sessions/expire) con la clave `checkout-expire:v1:<sessionId>`. Consulta de nuevo aunque el POST falle o devuelva una sesión expirada. Solo aplica la expiración a ORD cuando la lectura canónica confirma que la sesión expiró sin captura. Si sigue abierta, registra `EXPIRY_UNCERTAIN` y mantiene la reserva. Los reintentos vuelven a leer antes de enviar el mismo POST.
5. Si gana la captura, el worker guarda la primera evidencia canónica y su `verifiedAt` antes de invocar `CheckoutPaymentPort.confirm`. Ese valor es la primera verificación persistida por el backend, no `Charge.created`. Tras un rollback o reinicio se usa la misma evidencia. ORD materializa un único pedido con su outbox, o deja `CLOSED_UNFULFILLED / REFUND_PENDING` sin pedido si verifica el cargo tarde.
6. Si el primer lease llega al vencer `payBy` o después, bloquea la creación y deja `first_submitted_at` nulo. Sin una sesión ligada ni un aviso firmado, esto acredita que nunca se envió y permite liberar la revisión desde ORD, incluso tras perder el lease. Un marcador existente, aunque falte la sesión, obliga a conservar la reserva y conciliar: el envío pudo haber ocurrido.

V80 se conserva. Si el proceso cae entre la lectura canónica y su persistencia, la próxima lectura registra la primera evidencia recuperable. Para un intento posiblemente enviado sin sesión ni aviso correlacionable, la reserva queda pendiente de conciliación. Este corte mantiene una sola cuenta de prueba; [PAY-03](pay-03.md) ejecuta las devoluciones de prueba aprobadas.

PAY deduplica cargos por `(stripe_account, charge_id)`; ORD guarda una referencia opaca con unicidad global. Dentro de una sola cuenta y modo, ambos identifican el mismo cargo. Antes de habilitar varias cuentas o modos o admitir otro proveedor, definir el ámbito proveedor/cuenta/entorno en la evidencia que recibe ORD y mantener la deduplicación de los cargos históricos.

## Verificación local

Desde `luxurydelivery/`, con Java 21 y `DB_URL`, `DB_USER` y `DB_PASSWORD` de una base PostgreSQL/PostGIS aislada:

```bash
./mvnw -Dpay02.postgres.tests=true \
  -Dtest=PostgresStripeCheckoutTests,StripeCheckoutAdapterTests,StripeSandboxConfigurationTests test
```

Los tests sustituyen el transporte HTTP, conservan la serialización y el verificador del SDK y usan firmas y respuestas sintéticas. La prueba con Stripe test mode, SCA con el proveedor y el retorno nativo siguen pendientes.
