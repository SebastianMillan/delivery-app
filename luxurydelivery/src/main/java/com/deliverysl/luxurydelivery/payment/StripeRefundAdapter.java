package com.deliverysl.luxurydelivery.payment;

import com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.ProviderFailure;
import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.model.Refund;
import com.stripe.net.RequestOptions;
import com.stripe.param.RefundCreateParams;
import com.stripe.param.RefundListParams;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import static com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.Failure.*;
import static com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.hasPrefix;

final class StripeRefundAdapter {
    private static final String OPERATION = "luxury_refund_operation";
    private static final Duration REPLAY_WINDOW = Duration.ofHours(23);

    private final StripeClient client;
    private final String accountId;
    private final Clock clock;

    StripeRefundAdapter(StripeClient client, String accountId, Clock clock) {
        this.client = client;
        this.accountId = accountId;
        this.clock = clock;
    }

    record Target(String accountId, String chargeId, String intentId, long amount, String currency,
                  String idempotencyKey) {}

    enum Status {
        PENDING, REQUIRES_ACTION, SUCCEEDED, FAILED, CANCELED;

        boolean terminal() {
            return this == SUCCEEDED || this == FAILED || this == CANCELED;
        }
    }

    // Refunds do not expose livemode in this SDK; verify it on the original Charge.
    boolean canRefundFullAmount(Target target) {
        StripeCheckoutAdapter.requireCurrentAccount(client, accountId, target.accountId());
        try {
            var charge = client.v1().charges().retrieve(target.chargeId());
            if (charge == null || !target.chargeId().equals(charge.getId())
                    || !Boolean.FALSE.equals(charge.getLivemode()) || !Boolean.TRUE.equals(charge.getCaptured())
                    || !Boolean.TRUE.equals(charge.getPaid()) || !"succeeded".equals(charge.getStatus())
                    || !target.intentId().equals(charge.getPaymentIntent()) || !target.currency().equals(charge.getCurrency())
                    || !Objects.equals(charge.getAmount(), target.amount())
                    || !Objects.equals(charge.getAmountCaptured(), target.amount())) {
                throw new ProviderFailure(MISMATCH);
            }
            return Objects.equals(charge.getAmountRefunded(), 0L);
        } catch (StripeException ignored) {
            throw new ProviderFailure(PROVIDER_UNAVAILABLE);
        }
    }

    Optional<String> find(Target target) {
        try {
            var refunds = client.v1().refunds().list(RefundListParams.builder().setCharge(target.chargeId())
                    .setLimit(2L).build());
            if (refunds == null || refunds.getData() == null || !Boolean.FALSE.equals(refunds.getHasMore())
                    || refunds.getData().size() > 1) {
                throw new ProviderFailure(MISMATCH);
            }
            if (refunds.getData().isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(matchingId(target, refunds.getData().getFirst()));
        } catch (StripeException ignored) {
            throw new ProviderFailure(PROVIDER_UNAVAILABLE);
        }
    }

    String create(Target target, Instant firstSubmittedAt) {
        Instant now = clock.instant();
        if (firstSubmittedAt.isAfter(now) || !now.isBefore(firstSubmittedAt.plus(REPLAY_WINDOW))) {
            throw new ProviderFailure(RECONCILIATION_REQUIRED);
        }
        var params = RefundCreateParams.builder().setCharge(target.chargeId()).setAmount(target.amount())
                .putMetadata(OPERATION, target.idempotencyKey()).build();
        var options = RequestOptions.builder().setIdempotencyKey(target.idempotencyKey()).build();
        try {
            return matchingId(target, client.v1().refunds().create(params, options));
        } catch (StripeException ignored) {
            throw new ProviderFailure(CREATE_UNCERTAIN);
        }
    }

    Status read(Target target, String refundId) {
        try {
            var refund = client.v1().refunds().retrieve(refundId);
            if (!refundId.equals(matchingId(target, refund)) || refund.getStatus() == null) {
                throw new ProviderFailure(MISMATCH);
            }
            try {
                return Status.valueOf(refund.getStatus().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                throw new ProviderFailure(MISMATCH);
            }
        } catch (StripeException ignored) {
            throw new ProviderFailure(PROVIDER_UNAVAILABLE);
        }
    }

    private static String matchingId(Target target, Refund refund) {
        if (refund == null || !hasPrefix(refund.getId(), "re_") || !target.chargeId().equals(refund.getCharge())
                || !target.intentId().equals(refund.getPaymentIntent()) || !target.currency().equals(refund.getCurrency())
                || !Objects.equals(refund.getAmount(), target.amount()) || refund.getMetadata() == null
                || !target.idempotencyKey().equals(refund.getMetadata().get(OPERATION))) {
            throw new ProviderFailure(MISMATCH);
        }
        return refund.getId();
    }
}
