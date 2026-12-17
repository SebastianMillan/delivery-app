package com.deliverysl.luxurydelivery.payment;

import com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.CheckoutNotice;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Optional;

@Hidden
@RestController
@Profile(StripeDurableConfiguration.PROFILES)
@ConditionalOnProperty(name = "delivery.payments.stripe.mode", havingValue = "test")
class StripeWebhookController {
    static final String PATH = "/internal/payments/stripe/test-webhook";
    private static final int BODY_LIMIT = 256 * 1024;

    private final StripeCheckoutAdapter stripe;
    private final StripePaymentStore store;

    StripeWebhookController(StripeCheckoutAdapter stripe, StripePaymentStore store) {
        this.stripe = stripe;
        this.store = store;
    }

    @PostMapping(path = PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> receive(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(BODY_LIMIT + 1);
        if (body.length > BODY_LIMIT) {
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).build();
        }
        Optional<CheckoutNotice> notice;
        try {
            notice = stripe.verifyWebhook(body, request.getHeader("Stripe-Signature"));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().build();
        }
        notice.ifPresent(store::receive);
        return ResponseEntity.noContent().build();
    }
}
