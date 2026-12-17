package com.deliverysl.luxurydelivery.payment;

import com.stripe.StripeClient;
import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.StripeException;
import com.stripe.net.HttpClient;
import com.stripe.net.HttpHeaders;
import com.stripe.net.StripeRequest;
import com.stripe.net.StripeResponse;
import com.stripe.net.Webhook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.Failure.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

class StripeCheckoutAdapterTests {
    private static final String ACCOUNT = "acct_fixture";
    private static final String SECRET = "whsec_fixture";
    private static final String SESSION = "cs_test_fixture";
    private static final String INTENT = "pi_fixture";
    private static final String CHARGE = "ch_fixture";
    private static final String VERSION = "2026-11-18.endive";
    private static final Instant NOW = Instant.parse("2030-01-15T12:00:00Z");
    private static final Instant SUBMITTED_AT = NOW.minusSeconds(30);
    private static final UUID CHECKOUT_ID = UUID.fromString("08558c51-f50d-499d-bf6d-211af4bebb9b");
    private static final StripeCheckoutAdapter.Snapshot SNAPSHOT = snapshot(ACCOUNT, NOW.plusSeconds(600));
    private static final String CREATE_PATH = "/v1/checkout/sessions";
    private static final String SESSION_PATH = CREATE_PATH + "/" + SESSION;

    private final HttpClient transport = mock(HttpClient.class, CALLS_REAL_METHODS);
    private final StripeCheckoutAdapter adapter = new StripeCheckoutAdapter(
            StripeClient.builder().setApiKey("sk_test_fixture").setHttpClient(transport).setMaxNetworkRetries(0).build(),
            ACCOUNT, SECRET, URI.create("https://return.example.test/checkout/"), Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void setUpAccount() throws StripeException {
        respond("/v1/account", """
                {"object":"account","id":"acct_fixture"}
                """);
    }

    @Test
    void createsHostedCardCheckoutFromTheServerSnapshotWithThePinnedApiVersion() throws StripeException {
        respond(CREATE_PATH, session("open", "unpaid", "null"));

        assertThat(adapter.createSession(SNAPSHOT, SUBMITTED_AT)).isEqualTo(new StripeCheckoutAdapter.HostedSession(
                SESSION, URI.create("https://checkout.stripe.com/c/pay/cs_test_fixture")));

        StripeRequest post = requestsToCreate().getFirst();
        assertThat(post.method().name()).isEqualTo("POST");
        assertThat(post.headers().firstValue("Stripe-Version")).contains(VERSION);
        assertThat(post.headers().firstValue("Stripe-Account")).isEmpty();
        assertThat(post.headers().firstValue("Idempotency-Key")).contains("checkout-session:v1:" + CHECKOUT_ID);
        assertThat(URLDecoder.decode(post.content().stringContent(), StandardCharsets.UTF_8)).contains(
                "mode=payment",
                "ui_mode=hosted_page",
                "client_reference_id=" + CHECKOUT_ID,
                "allowed_payment_method_types[0]=card",
                "payment_intent_data[capture_method]=automatic",
                "adaptive_pricing[enabled]=false",
                "line_items[0][price_data][unit_amount]=1090",
                "line_items[0][price_data][currency]=eur",
                "expires_at=" + SUBMITTED_AT.plusSeconds(3600).getEpochSecond(),
                "success_url=https://return.example.test/checkout/success?session_id={CHECKOUT_SESSION_ID}",
                "cancel_url=https://return.example.test/checkout/cancel");
    }

    @Test
    void losesTheCreateResponseAndCanResendOnlyTheSameOperationWithinTheWindow() throws StripeException {
        when(transport.request(argThat(request -> pathIs(request, CREATE_PATH))))
                .thenThrow(new ApiConnectionException("simulated lost response"))
                .thenReturn(response(session("open", "unpaid", "null")));

        assertFailure(CREATE_UNCERTAIN, () -> adapter.createSession(SNAPSHOT, SUBMITTED_AT));
        assertThat(adapter.createSession(SNAPSHOT, SUBMITTED_AT).sessionId()).isEqualTo(SESSION);
        assertFailure(RECONCILIATION_REQUIRED, () -> adapter.createSession(SNAPSHOT, NOW.minusSeconds(25 * 60)));
        assertFailure(RECONCILIATION_REQUIRED, () -> adapter.createSession(snapshot(ACCOUNT, NOW), SUBMITTED_AT));

        List<StripeRequest> requests = requestsToCreate();
        assertThat(requests).hasSize(2);
        assertThat(requests.get(0).headers().firstValue("Idempotency-Key"))
                .isEqualTo(requests.get(1).headers().firstValue("Idempotency-Key"));
        assertThat(requests.get(0).content().stringContent()).isEqualTo(requests.get(1).content().stringContent());
    }

    @ParameterizedTest
    @CsvSource({
            "400, invalid_request_error, CREATE_REJECTED",
            "400, idempotency_error, RECONCILIATION_REQUIRED",
            "409, invalid_request_error, CREATE_UNCERTAIN",
            "500, api_error, CREATE_UNCERTAIN"
    })
    void distinguishesRejectedAndUncertainCreates(int status, String errorType, StripeCheckoutAdapter.Failure expected)
            throws StripeException {
        var response = new StripeResponse(status, HttpHeaders.of(Map.of("Request-Id", List.of("req_fixture"))),
                """
                {"error":{"type":"%s","message":"simulated Stripe error"}}
                """.formatted(errorType));
        doReturn(response).when(transport).request(argThat(request -> pathIs(request, CREATE_PATH)));

        assertFailure(expected, () -> adapter.createSession(SNAPSHOT, SUBMITTED_AT));
        assertThat(requestsToCreate()).hasSize(1);
    }

    @Test
    void rejectsAnotherStripeAccountBeforeReadingOrCreatingASession() throws StripeException {
        assertFailure(MISMATCH, () -> adapter.createSession(snapshot("acct_other", SNAPSHOT.payBy()), SUBMITTED_AT));
        verifyNoInteractions(transport);

        respond("/v1/account", """
                {"object":"account","id":"acct_other"}
                """);
        assertFailure(MISMATCH, () -> adapter.createSession(SNAPSHOT, SUBMITTED_AT));
        assertFailure(MISMATCH, () -> adapter.reconcile(SNAPSHOT, SESSION));
        verify(transport, times(2)).request(any());
        verify(transport, never()).request(argThat(request -> pathIs(request, CREATE_PATH) || pathIs(request, SESSION_PATH)));
    }

    @Test
    void acceptsOnlyTheOriginalBodyAndUsesTheNoticeAsAReferenceForCanonicalReconciliation() throws Exception {
        String body = webhook("checkout.session.expired", "", false, VERSION);
        String signature = signature(body, NOW);
        var notice = adapter.verifyWebhook(body.getBytes(StandardCharsets.UTF_8), signature).orElseThrow();
        assertThat(notice).isEqualTo(new StripeCheckoutAdapter.CheckoutNotice(
                "evt_fixture", "checkout.session.expired", ACCOUNT, SESSION, CHECKOUT_ID));
        assertThatIllegalArgumentException().isThrownBy(() ->
                adapter.verifyWebhook(body.strip().getBytes(StandardCharsets.UTF_8), signature));
        String staleSignature = signature(body, NOW.minusSeconds(301));
        assertThatIllegalArgumentException().isThrownBy(() ->
                adapter.verifyWebhook(body.getBytes(StandardCharsets.UTF_8), staleSignature));
        assertThatIllegalArgumentException().isThrownBy(() ->
                adapter.verifyWebhook(body.getBytes(StandardCharsets.UTF_8), "t,v1"));
        verifyNoInteractions(transport);

        // Even a delayed expiry notice is just a reference; Stripe still shows the captured payment.
        respond(SESSION_PATH, session("complete", "paid", capturedIntent()));
        var expiredLocally = snapshot(ACCOUNT, NOW.minusSeconds(1));
        assertThat(adapter.reconcile(expiredLocally, notice.sessionId())).isEqualTo(
                new StripeCheckoutAdapter.Captured(CHECKOUT_ID, ACCOUNT, SESSION, INTENT, CHARGE, 1090, "EUR", NOW));
        verify(transport).request(argThat(request -> pathIs(request, SESSION_PATH)
                && request.params().get("expand").equals(List.of("payment_intent.latest_charge"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {",\"account\":\"acct_other\"", ",\"context\":\"ctx_other\"", "live", "version"})
    void rejectsAnotherWebhookScopeEvenWhenItsSignatureMatches(String mismatch) throws Exception {
        String fields = mismatch.startsWith(",") ? mismatch : "";
        String apiVersion = mismatch.equals("version") ? "2026-10-28.endive" : VERSION;
        String body = webhook("checkout.session.completed", fields, mismatch.equals("live"), apiVersion);

        String signature = signature(body, NOW);
        assertThatIllegalArgumentException().isThrownBy(() ->
                adapter.verifyWebhook(body.getBytes(StandardCharsets.UTF_8), signature));
        verifyNoInteractions(transport);
    }

    @Test
    void ignoresOtherSignedEventTypesWithoutQueryingStripe() throws Exception {
        String body = webhook("charge.succeeded", "", false, VERSION);
        assertThat(adapter.verifyWebhook(body.getBytes(StandardCharsets.UTF_8), signature(body, NOW))).isEmpty();
        verifyNoInteractions(transport);
    }

    @Test
    void aCompletedNoticeAndAnUnpaidSessionDuringAuthenticationDoNotConfirmPayment() throws Exception {
        String body = webhook("checkout.session.completed", "", false, VERSION);
        var notice = adapter.verifyWebhook(body.getBytes(StandardCharsets.UTF_8), signature(body, NOW)).orElseThrow();
        respond(SESSION_PATH, session("open", "unpaid", """
                {"id":"pi_fixture","object":"payment_intent","status":"requires_action"}
                """));
        assertThat(adapter.reconcile(SNAPSHOT, notice.sessionId())).isEqualTo(StripeCheckoutAdapter.Uncaptured.PENDING);

        respond(SESSION_PATH, session("expired", "unpaid", """
                {"id":"pi_fixture","object":"payment_intent","status":"processing"}
                """));
        assertThat(adapter.reconcile(SNAPSHOT, SESSION)).isEqualTo(StripeCheckoutAdapter.Uncaptured.PENDING);

        respond(SESSION_PATH, session("expired", "unpaid", "null"));
        assertThat(adapter.reconcile(SNAPSHOT, SESSION)).isEqualTo(StripeCheckoutAdapter.Uncaptured.EXPIRED);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            "id":"cs_test_fixture" | "id":"cs_test_other"
            "livemode":false       | "livemode":true
            "amount_total":1090   | "amount_total":1091
            "currency":"eur"      | "currency":"usd"
            "payment_method_types":["card"] | "payment_method_types":["card","link"]
            "amount_received":1090 | "amount_received":1000
            "captured":true         | "captured":false
            "payment_intent":"pi_fixture" | "payment_intent":"pi_other"
            """)
    void rejectsMismatchesInTheCanonicalPayment(String original, String changed) throws StripeException {
        String valid = session("complete", "paid", capturedIntent());
        assertThat(valid).contains(original);
        respond(SESSION_PATH, valid.replaceFirst(Pattern.quote(original), changed));
        assertFailure(MISMATCH, () -> adapter.reconcile(SNAPSHOT, SESSION));
    }

    @Test
    void rejectsAChangedCheckoutReferenceAndKeepsProviderFailuresDistinctFromBusinessStates() throws StripeException {
        respond(SESSION_PATH, session("complete", "paid", capturedIntent()).replace(
                CHECKOUT_ID.toString(), UUID.randomUUID().toString()));
        assertFailure(MISMATCH, () -> adapter.reconcile(SNAPSHOT, SESSION));

        when(transport.request(argThat(request -> pathIs(request, SESSION_PATH))))
                .thenThrow(new ApiConnectionException("simulated provider unavailable"));
        assertFailure(PROVIDER_UNAVAILABLE, () -> adapter.reconcile(SNAPSHOT, SESSION));
    }

    private List<StripeRequest> requestsToCreate() throws StripeException {
        var requests = ArgumentCaptor.forClass(StripeRequest.class);
        verify(transport, atLeastOnce()).request(requests.capture());
        return requests.getAllValues().stream().filter(request -> pathIs(request, CREATE_PATH)).toList();
    }

    private void respond(String path, String json) throws StripeException {
        doReturn(response(json)).when(transport).request(argThat(request -> pathIs(request, path)));
    }

    private static boolean pathIs(StripeRequest request, String path) {
        return request != null && request.url().getPath().equals(path);
    }

    private static StripeResponse response(String json) {
        return new StripeResponse(200, HttpHeaders.of(Map.of("Request-Id", List.of("req_fixture"))), json);
    }

    private static void assertFailure(StripeCheckoutAdapter.Failure expected, Runnable action) {
        assertThatExceptionOfType(StripeCheckoutAdapter.ProviderFailure.class)
                .isThrownBy(action::run).satisfies(failure -> assertThat(failure.reason()).isEqualTo(expected));
    }

    private static StripeCheckoutAdapter.Snapshot snapshot(String account, Instant payBy) {
        return new StripeCheckoutAdapter.Snapshot(CHECKOUT_ID, account, 1090, "EUR", payBy);
    }

    private static String session(String status, String paymentStatus, String intent) {
        return """
                {"id":"%s","object":"checkout.session","livemode":false,"mode":"payment","ui_mode":"hosted_page",
                 "client_reference_id":"%s","amount_total":1090,"currency":"eur","payment_method_types":["card"],
                 "status":"%s","payment_status":"%s","payment_intent":%s,
                 "url":"https://checkout.stripe.com/c/pay/cs_test_fixture"}
                """.formatted(SESSION, CHECKOUT_ID, status, paymentStatus, intent);
    }

    private static String capturedIntent() {
        return """
                {"id":"pi_fixture","object":"payment_intent","livemode":false,"status":"succeeded",
                 "capture_method":"automatic","amount":1090,"amount_received":1090,"currency":"eur",
                 "latest_charge":{"id":"ch_fixture","object":"charge","livemode":false,"status":"succeeded",
                 "paid":true,"captured":true,"amount":1090,"amount_captured":1090,"currency":"eur",
                 "payment_intent":"pi_fixture","payment_method_details":{"type":"card"}}}
                """;
    }

    private static String webhook(String type, String extraFields, boolean livemode, String version) {
        return """
                {
                  "id":"evt_fixture","object":"event","type":"%s","api_version":"%s","livemode":%s %s,
                  "data":{"object":%s}
                }
                """.formatted(type, version, livemode, extraFields, session("complete", "paid", "\"pi_fixture\""));
    }

    private static String signature(String body, Instant instant) throws Exception {
        return Webhook.Signature.generateSignatureHeader(body, SECRET, instant.getEpochSecond());
    }
}
