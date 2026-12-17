# PAY-02 · Stripe con persistencia en sandbox

`StripeCheckoutAdapter` implementa Checkout para la cuenta propia del piloto, en EUR y en modo de prueba. Usa [`com.stripe:stripe-java:34.2.0`](https://github.com/stripe/stripe-java/releases/tag/v34.2.0), cuyo [código fija la API `2026-11-18.endive`](https://github.com/stripe/stripe-java/blob/v34.2.0/src/main/java/com/stripe/ApiVersion.java). El mismo valor se exige en el webhook v1 y se comprueba en la cabecera de las peticiones generadas por el SDK. En esta versión `ui_mode=hosted_page` aloja Checkout en Stripe y `allowed_payment_method_types=[card]` limita los métodos elegibles a tarjeta.

El proceso durable y `POST /internal/payments/stripe/test-webhook` solo existen con `postgres` y `stripe-sandbox`, `delivery.payments.stripe.mode=test` y sin perfiles `prod` o `production`. Usar una base aislada. El adaptador requiere `delivery.payments.stripe.{api-key,webhook-secret,account-id,return-base-url}`: clave `sk_test_` o `rk_test_`, secreto del webhook de la misma cuenta en test y URL base HTTPS propia. Consultar `/v1/account` comprueba la cuenta de la clave antes de abrir o conciliar una sesión. Los webhooks de cuenta propia omiten `account`; se rechazan los de Connect, los de organización y los de modo real.

## Recorrido durable

1. `POST /api/v1/checkouts` reserva el intento vía `CheckoutPaymentPort.prepare` y encola en la misma transacción la referencia ORD y el snapshot monetario de servidor. El worker obtiene un lease PostgreSQL y fija `first_submitted_at` antes de llamar a Stripe fuera de la transacción. `client_reference_id` y la clave `checkout-session:v1:<checkoutId>` usan el UUID del intento, no la clave del cliente.
2. La sesión ligada se consulta por ID; el GET autenticado del propietario devuelve `paymentUrl` si aún se puede usar según el plazo local. Una respuesta incierta mantiene la reserva: consultar la sesión conocida o recuperar el ID desde un aviso firmado. Si todavía falta el ID, un reenvío en plazo conserva clave, cuenta, snapshot, URLs y primera fecha. La sesión expira en Stripe una hora después del primer envío; no se reenvía tras `payBy` o 25 minutos del primer envío. Un rechazo, una discrepancia o el fin de esa ventana bloquean nuevos POST del intento, pero no la conciliación.
3. El webhook verifica los bytes originales y `Stripe-Signature`. Para `checkout.session.completed` y `checkout.session.expired`, inserta en V80 las referencias autenticadas y deduplica por cuenta/evento antes de `204`. Otros eventos firmados se ignoran. El worker lee periódicamente el estado canónico y usa el inbox para recuperar una sesión si se perdió su ID; ni el aviso ni el retorno del navegador confirman un pago.
4. El worker guarda la primera evidencia canónica de captura y su `verifiedAt` antes de invocar `CheckoutPaymentPort.confirm`. Ese valor es la primera verificación persistida por el backend, no `Charge.created`. Si ORD revierte o el worker cae después del commit de ORD, otro worker usa la misma evidencia desde PostgreSQL. ORD materializa un único pedido con su outbox, o deja `CLOSED_UNFULFILLED / REFUND_PENDING` sin pedido si el cargo se verificó tarde. Solo `CheckoutPaymentPort.expire`, tras comprobar la expiración canónica sin captura, libera una revisión reservada.

La migración `V80__stripe_checkout_delivery.sql` es aditiva. Un lease vencido permite retomar el trabajo. Si el proceso cae entre recibir la confirmación canónica y persistirla, la próxima lectura registra la primera evidencia recuperable. Sin una sesión canónica o aviso correlacionable fuera de la ventana de reenvío, la reserva queda pendiente de conciliación. Este corte observa la caducidad en Stripe; la expiración activa de sesiones abiertas y los reembolsos quedan pendientes. No habilita el modo real.

## Verificación local

Desde `luxurydelivery/`, con Java 21 y `DB_URL`, `DB_USER` y `DB_PASSWORD` de una base PostgreSQL/PostGIS aislada:

```bash
./mvnw -Dpay02.postgres.tests=true \
  -Dtest=PostgresStripeCheckoutTests,StripeCheckoutAdapterTests,StripeSandboxConfigurationTests test
```

Los tests sustituyen el transporte HTTP, conservan la serialización y el verificador del SDK y usan firmas y respuestas sintéticas. La prueba con Stripe test mode, SCA con el proveedor y el retorno nativo siguen pendientes.
