package com.deliverysl.luxurydelivery.payment;

import com.stripe.Stripe;
import com.stripe.StripeClient;
import com.stripe.exception.IdempotencyException;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.checkout.Session;
import com.stripe.net.RequestOptions;
import com.stripe.net.Webhook;
import com.stripe.param.checkout.SessionCreateParams;
import com.stripe.param.checkout.SessionRetrieveParams;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.Failure.*;

public final class StripeCheckoutAdapter {
    public static final String API_VERSION = "2026-11-18.endive";
    private static final Duration CREATE_WINDOW = Duration.ofMinutes(25);
    private static final Duration SESSION_TTL = Duration.ofHours(1);
    private static final List<String> CARD_ONLY = List.of("card");
    private static final SessionRetrieveParams EXPANDED_PAYMENT = SessionRetrieveParams.builder()
            .addExpand("payment_intent.latest_charge")
            .build();

    private final StripeClient client;
    private final String accountId;
    private final String webhookSecret;
    private final String returnBaseUrl;
    private final Clock clock;

    StripeCheckoutAdapter(StripeClient client, String accountId, String webhookSecret, URI returnBaseUrl, Clock clock) {
        if (!API_VERSION.equals(Stripe.API_VERSION)) {
            throw new IllegalStateException("El SDK Stripe no coincide con la versión API esperada.");
        }
        if (!accountId.matches("acct_[a-zA-Z0-9]+") || !webhookSecret.matches("whsec_[a-zA-Z0-9]+")) {
            throw new IllegalArgumentException("Cuenta Stripe o secreto de webhook de test inválidos.");
        }
        if (!isHttps(returnBaseUrl) || returnBaseUrl.getRawQuery() != null || returnBaseUrl.getRawFragment() != null) {
            throw new IllegalArgumentException("Stripe requiere una URL de retorno HTTPS propia sin consulta ni fragmento.");
        }
        this.client = client;
        this.accountId = accountId;
        this.webhookSecret = webhookSecret;
        this.returnBaseUrl = returnBaseUrl.toASCIIString().replaceFirst("/+$", "");
        this.clock = clock;
    }

    public record Snapshot(UUID checkoutId, String stripeAccountId, long totalMinor, String currency, Instant payBy) {
        public Snapshot {
            Objects.requireNonNull(checkoutId);
            Objects.requireNonNull(stripeAccountId);
            Objects.requireNonNull(payBy);
            if (totalMinor <= 0 || !"EUR".equals(currency)) {
                throw new IllegalArgumentException("El snapshot del piloto requiere un total positivo en EUR.");
            }
        }
    }

    public record HostedSession(String sessionId, URI paymentUrl) {}

    String accountId() {
        return accountId;
    }

    StripeRefundAdapter refunds() {
        return new StripeRefundAdapter(client, accountId, clock);
    }

    public record CheckoutNotice(String eventId, String type, String stripeAccountId, String sessionId,
                                 UUID checkoutId) {}

    public sealed interface PaymentResult {}

    public enum Uncaptured implements PaymentResult { PENDING, EXPIRED }

    public record Captured(UUID checkoutId, String stripeAccountId, String sessionId, String paymentIntentId,
                           String chargeId, long totalMinor, String currency, Instant verifiedAt)
            implements PaymentResult {}

    public enum Failure {
        CREATE_UNCERTAIN, CREATE_REJECTED, EXPIRY_UNCERTAIN, RECONCILIATION_REQUIRED, PROVIDER_UNAVAILABLE, MISMATCH
    }

    public static final class ProviderFailure extends RuntimeException {
        private final Failure reason;

        ProviderFailure(Failure reason) {
            super("Resultado del adaptador Stripe: " + reason);
            this.reason = reason;
        }

        public Failure reason() {
            return reason;
        }
    }

    // El llamador conserva firstSubmittedAt y el snapshot antes de enviar el primer POST.
    public HostedSession createSession(Snapshot snapshot, Instant firstSubmittedAt) {
        requireCreateWindow(snapshot, firstSubmittedAt);
        requireCurrentAccount(snapshot);
        requireCreateWindow(snapshot, firstSubmittedAt);

        var params = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setUiMode(SessionCreateParams.UiMode.HOSTED_PAGE)
                .setClientReferenceId(snapshot.checkoutId().toString())
                .setExpiresAt(firstSubmittedAt.plus(SESSION_TTL).getEpochSecond())
                .setSuccessUrl(returnBaseUrl + "/success?session_id={CHECKOUT_SESSION_ID}")
                .setCancelUrl(returnBaseUrl + "/cancel")
                .addAllowedPaymentMethodType(SessionCreateParams.AllowedPaymentMethodType.CARD)
                .setAdaptivePricing(SessionCreateParams.AdaptivePricing.builder().setEnabled(false).build())
                .setPaymentIntentData(SessionCreateParams.PaymentIntentData.builder()
                        .setCaptureMethod(SessionCreateParams.PaymentIntentData.CaptureMethod.AUTOMATIC)
                        .build())
                .addLineItem(SessionCreateParams.LineItem.builder()
                        .setQuantity(1L)
                        .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                                .setUnitAmount(snapshot.totalMinor())
                                .setCurrency("eur")
                                .setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder()
                                        .setName("Pedido Luxury Delivery")
                                        .build())
                                .build())
                        .build())
                .build();
        var options = RequestOptions.builder().setIdempotencyKey("checkout-session:v1:" + snapshot.checkoutId()).build();

        Session session;
        try {
            session = client.v1().checkout().sessions().create(params, options);
        } catch (StripeException e) {
            Integer status = e.getStatusCode();
            if (e instanceof IdempotencyException) throw new ProviderFailure(RECONCILIATION_REQUIRED);
            if (status != null && List.of(400, 401, 403, 404, 422).contains(status)) {
                throw new ProviderFailure(CREATE_REJECTED);
            }
            throw new ProviderFailure(CREATE_UNCERTAIN);
        }
        if (session == null) throw new ProviderFailure(CREATE_UNCERTAIN);
        requireMatchingSession(snapshot, session, session.getId());
        return new HostedSession(session.getId(), "open".equals(session.getStatus()) ? hostedUrl(session) : null);
    }

    public Optional<CheckoutNotice> verifyWebhook(byte[] originalBody, String signatureHeader) {
        if (originalBody == null || signatureHeader == null || signatureHeader.isBlank()) {
            throw invalidWebhook();
        }
        try {
            String payload = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(originalBody)).toString();
            var event = Webhook.constructEvent(payload, signatureHeader, webhookSecret, Webhook.DEFAULT_TOLERANCE, clock);
            if (event == null || !"event".equals(event.getObject()) || !Boolean.FALSE.equals(event.getLivemode())
                    || !API_VERSION.equals(event.getApiVersion()) || event.getAccount() != null || event.getContext() != null
                    || !hasPrefix(event.getId(), "evt_") || event.getType() == null) {
                throw invalidWebhook();
            }
            if (!"checkout.session.completed".equals(event.getType())
                    && !"checkout.session.expired".equals(event.getType())) {
                return Optional.empty();
            }
            if (!(event.getDataObjectDeserializer().getObject().orElse(null) instanceof Session session)
                    || !hasPrefix(session.getId(), "cs_test_") || !Boolean.FALSE.equals(session.getLivemode())) {
                throw invalidWebhook();
            }
            UUID checkoutId = UUID.fromString(session.getClientReferenceId());
            return Optional.of(new CheckoutNotice(event.getId(), event.getType(), accountId, session.getId(), checkoutId));
        } catch (CharacterCodingException | SignatureVerificationException | RuntimeException ignored) {
            // El SDK usa excepciones no comprobadas para JSON y cabeceras malformados.
            throw invalidWebhook();
        }
    }

    // El ID viene de un enlace persistido o un aviso firmado. Si venció el plazo, puede solicitar la expiración.
    public PaymentResult reconcile(Snapshot snapshot, String sessionId) {
        if (!hasPrefix(sessionId, "cs_test_")) throw new ProviderFailure(MISMATCH);
        requireCurrentAccount(snapshot);
        Session session = retrieveMatchingSession(snapshot, sessionId);
        if (!clock.instant().isBefore(snapshot.payBy()) && isOpenAndUnpaid(session)) {
            session = expireAndRead(snapshot, sessionId);
        }

        var intent = session.getPaymentIntentObject();
        if ("unpaid".equals(session.getPaymentStatus())) {
            if ("expired".equals(session.getStatus())) {
                boolean noCapture = session.getPaymentIntent() == null
                        || (intent != null && "canceled".equals(intent.getStatus()) && Long.valueOf(0).equals(intent.getAmountReceived()));
                return noCapture ? Uncaptured.EXPIRED : Uncaptured.PENDING;
            }
            if ("open".equals(session.getStatus()) || "complete".equals(session.getStatus())) return Uncaptured.PENDING;
        }
        if (!"complete".equals(session.getStatus()) || !"paid".equals(session.getPaymentStatus())) {
            throw new ProviderFailure(MISMATCH);
        }
        if (intent == null || !hasPrefix(intent.getId(), "pi_") || !Boolean.FALSE.equals(intent.getLivemode())
                || !"succeeded".equals(intent.getStatus()) || !"automatic".equals(intent.getCaptureMethod())
                || !"eur".equals(intent.getCurrency()) || !Objects.equals(intent.getAmount(), snapshot.totalMinor())
                || !Objects.equals(intent.getAmountReceived(), snapshot.totalMinor())) {
            throw new ProviderFailure(MISMATCH);
        }
        var charge = intent.getLatestChargeObject();
        if (charge == null || !hasPrefix(charge.getId(), "ch_") || !Boolean.FALSE.equals(charge.getLivemode())
                || !Boolean.TRUE.equals(charge.getPaid()) || !Boolean.TRUE.equals(charge.getCaptured())
                || !"succeeded".equals(charge.getStatus()) || !intent.getId().equals(charge.getPaymentIntent())
                || !"eur".equals(charge.getCurrency()) || !Objects.equals(charge.getAmount(), snapshot.totalMinor())
                || !Objects.equals(charge.getAmountCaptured(), snapshot.totalMinor())
                || charge.getPaymentMethodDetails() == null || !"card".equals(charge.getPaymentMethodDetails().getType())) {
            throw new ProviderFailure(MISMATCH);
        }
        return new Captured(snapshot.checkoutId(), accountId, sessionId, intent.getId(), charge.getId(),
                snapshot.totalMinor(), snapshot.currency(), clock.instant());
    }

    private Session expireAndRead(Snapshot snapshot, String sessionId) {
        var options = RequestOptions.builder().setIdempotencyKey("checkout-expire:v1:" + sessionId).build();
        try {
            client.v1().checkout().sessions().expire(sessionId, options);
        } catch (StripeException ignored) {
            // A capture can win the race, or Stripe can expire the session and lose the response.
        }
        Session session = retrieveMatchingSession(snapshot, sessionId);
        if (isOpenAndUnpaid(session)) {
            throw new ProviderFailure(EXPIRY_UNCERTAIN);
        }
        return session;
    }

    private Session retrieveMatchingSession(Snapshot snapshot, String sessionId) {
        Session session;
        try {
            session = client.v1().checkout().sessions().retrieve(sessionId, EXPANDED_PAYMENT);
        } catch (StripeException e) {
            throw new ProviderFailure(PROVIDER_UNAVAILABLE);
        }
        requireMatchingSession(snapshot, session, sessionId);
        return session;
    }

    private static boolean isOpenAndUnpaid(Session session) {
        return "open".equals(session.getStatus()) && "unpaid".equals(session.getPaymentStatus());
    }

    private void requireCreateWindow(Snapshot snapshot, Instant firstSubmittedAt) {
        Instant now = clock.instant();
        if (firstSubmittedAt.isAfter(now) || !now.isBefore(firstSubmittedAt.plus(CREATE_WINDOW))
                || !now.isBefore(snapshot.payBy())) {
            throw new ProviderFailure(RECONCILIATION_REQUIRED);
        }
    }

    private void requireCurrentAccount(Snapshot snapshot) {
        requireCurrentAccount(client, accountId, snapshot.stripeAccountId());
    }

    static void requireCurrentAccount(StripeClient client, String accountId, String expectedAccount) {
        if (!accountId.equals(expectedAccount)) throw new ProviderFailure(MISMATCH);
        try {
            var account = client.v1().accounts().retrieveCurrent();
            if (account == null || !accountId.equals(account.getId())) throw new ProviderFailure(MISMATCH);
        } catch (StripeException e) {
            throw new ProviderFailure(PROVIDER_UNAVAILABLE);
        }
    }

    private static void requireMatchingSession(Snapshot snapshot, Session session, String sessionId) {
        if (session == null || !hasPrefix(sessionId, "cs_test_") || !sessionId.equals(session.getId())
                || !Boolean.FALSE.equals(session.getLivemode()) || !"payment".equals(session.getMode())
                || !"hosted_page".equals(session.getUiMode()) || !CARD_ONLY.equals(session.getPaymentMethodTypes())
                || !snapshot.checkoutId().toString().equals(session.getClientReferenceId())
                || !"eur".equals(session.getCurrency()) || !Objects.equals(session.getAmountTotal(), snapshot.totalMinor())) {
            throw new ProviderFailure(MISMATCH);
        }
    }

    private static URI hostedUrl(Session session) {
        try {
            URI url = URI.create(Objects.toString(session.getUrl(), ""));
            if (isHttps(url) && "checkout.stripe.com".equalsIgnoreCase(url.getHost())) return url;
        } catch (IllegalArgumentException ignored) {
            // Una respuesta inválida se reconcilia igual que cualquier discrepancia.
        }
        throw new ProviderFailure(MISMATCH);
    }

    private static boolean isHttps(URI url) {
        return "https".equalsIgnoreCase(url.getScheme()) && url.getHost() != null && url.getRawUserInfo() == null;
    }

    static boolean hasPrefix(String value, String prefix) {
        return value != null && value.startsWith(prefix) && value.length() > prefix.length();
    }

    private static IllegalArgumentException invalidWebhook() {
        return new IllegalArgumentException("Webhook Stripe inválido para esta configuración de test.");
    }
}
