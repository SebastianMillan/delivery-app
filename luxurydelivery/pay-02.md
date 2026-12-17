# PAY-02 · Adaptador Stripe aislado

`StripeCheckoutAdapter` implementa Checkout para la cuenta propia del piloto, en EUR y en modo de prueba. Usa [`com.stripe:stripe-java:34.2.0`](https://github.com/stripe/stripe-java/releases/tag/v34.2.0), cuyo [código fija la API `2026-11-18.endive`](https://github.com/stripe/stripe-java/blob/v34.2.0/src/main/java/com/stripe/ApiVersion.java). El mismo valor se exige en el webhook v1 y se comprueba en la cabecera de las peticiones generadas por el SDK. En esta versión `ui_mode=hosted_page` aloja Checkout en Stripe y `allowed_payment_method_types=[card]` limita los métodos elegibles a tarjeta.

El bean solo existe con el perfil `stripe-sandbox`, `delivery.payments.stripe.mode=test` y sin perfiles `prod` o `production`. Requiere `delivery.payments.stripe.{api-key,webhook-secret,account-id,return-base-url}`: clave `sk_test_` o `rk_test_`, secreto del webhook de la misma cuenta en test y URL base HTTPS propia. Consultar `/v1/account` comprueba la cuenta de la clave antes de abrir o conciliar una sesión. Los webhooks de cuenta propia omiten `account`; se rechazan los de Connect, los de organización y los de modo real. Activar el perfil carga el adaptador; este corte no publica un endpoint ni lo invoca desde el checkout.

## Handoff para ORD-02 y el proceso durable

1. Construir `Snapshot` con UUID del intento, cuenta, total y moneda de la [cotización persistida](../contracts/README.md#puntos-de-integración-entre-dominios), más `payBy`. Persistir el primer `firstSubmittedAt` y conservar los mismos parámetros antes de enviar el `POST`, fuera de la transacción de pedido. `client_reference_id` y `checkout-session:v1:<checkoutId>` usan el UUID del intento, no la clave aportada por el cliente. La devolución del navegador solo provoca una consulta autenticada.
2. `createSession` devuelve la referencia de Stripe y la URL alojada. Persistir la referencia para que una sesión conocida se consulte por ID. La expiración en Stripe se fija una hora después del primer envío; es independiente de `payBy`. No se abre ni se reenvía tras `payBy` o tras 25 minutos del primer envío, lo que deja margen para el mínimo de 30 minutos de `expires_at` y para la retención de claves de Stripe.
3. Ante `CREATE_UNCERTAIN` (respuesta perdida, conflicto concurrente, error de servidor), conservar la reserva de checkout y conciliar usando el ID persistido o un aviso firmado correlacionado. Si falta el ID y se decide reenviar dentro de la ventana, conservar exactamente la misma clave, cuenta, snapshot, URLs y `firstSubmittedAt`; nunca abrir otra sesión para resolver la incertidumbre. `CREATE_REJECTED` indica rechazo de esa petición, y no resuelve una incertidumbre anterior. `RECONCILIATION_REQUIRED`, `PROVIDER_UNAVAILABLE` y `MISMATCH` requieren conciliación o intervención, sin marcar el intento como pagado ni liberar automáticamente la reserva.
4. Pasar los bytes originales y `Stripe-Signature` a `verifyWebhook`. Un `CheckoutNotice` contiene referencias, no el estado de pago. Persistir y deduplicar por cuenta y evento antes de responder, comprobar que el aviso coincide con la sesión ligada si ya existe y llamar a `reconcile` con la sesión esperada y el snapshot. La lectura canónica verifica el vínculo intento–sesión–PaymentIntent–cargo, cuenta, modo, total y moneda. `EXPIRED` requiere una sesión vencida y ausencia de captura confirmada por Stripe. La caducidad local de ORD-01 (`expireWithoutProvider`) no puede liberar una revisión enviada a Stripe. Una captura verificada se devuelve incluso después de `payBy`.
5. El resultado `Captured` incluye `verifiedAt`: hora de la verificación canónica medida por el backend. `Charge.created` es la creación del cargo, no una prueba de cuándo se capturó tras SCA. Para la [política provisional PAY-01](../sandbox/pay-01/README.md), ORD debe aplicar el resultado verificado en plazo una sola vez; si se verifica fuera de plazo, debe registrar el cargo e iniciar la devolución sin abrir pedido. Si el contrato necesita además un instante exacto del proveedor, queda por definir su fuente antes de publicarlo.

Quedan pendientes el inbox, la caducidad activa de sesiones abiertas en Stripe, la recuperación durable tras reinicios, la integración con ORD-02 y los reembolsos de PAY-03. No se asigna ninguna migración en este corte.

## Verificación local

Desde `luxurydelivery/`, con Java 21:

```bash
./mvnw -Dtest=StripeCheckoutAdapterTests,StripeSandboxConfigurationTests test
```

Los tests sustituyen el transporte HTTP, conservan la serialización y el verificador del SDK y usan firmas y respuestas sintéticas. La prueba contra Stripe test mode, SCA con el proveedor y el retorno nativo siguen pendientes.
