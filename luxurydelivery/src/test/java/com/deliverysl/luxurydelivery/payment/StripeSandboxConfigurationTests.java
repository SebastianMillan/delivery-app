package com.deliverysl.luxurydelivery.payment;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class StripeSandboxConfigurationTests {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(StripeSandboxConfiguration.class);

    @ParameterizedTest
    @CsvSource({
            "default, test",
            "stripe-sandbox, off",
            "stripe-sandbox, live",
            "'stripe-sandbox,production', test",
            "'stripe-sandbox,prod', test"
    })
    void requiresAnExplicitTestModeOutsideProduction(String profiles, String mode) {
        contextRunner.withPropertyValues("spring.profiles.active=" + profiles, "delivery.payments.stripe.mode=" + mode)
                .run(context -> assertThat(context).doesNotHaveBean(StripeCheckoutAdapter.class));
    }

    @ParameterizedTest
    @CsvSource({
            "postgres, test",
            "stripe-sandbox, test",
            "'postgres,stripe-sandbox', live",
            "'postgres,stripe-sandbox,production', test",
            "'postgres,stripe-sandbox,prod', test"
    })
    void durableWorkerAndWebhookAreOnlyAvailableInTheExplicitPostgresSandbox(String profiles, String mode) {
        new ApplicationContextRunner()
                .withUserConfiguration(StripeDurableConfiguration.class, StripeWebhookController.class)
                .withPropertyValues("spring.profiles.active=" + profiles, "delivery.payments.stripe.mode=" + mode)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(StripeCheckoutWorker.class);
                    assertThat(context).doesNotHaveBean(StripeRefundWorker.class);
                    assertThat(context).doesNotHaveBean(StripeWebhookController.class);
                    assertThat(context).doesNotHaveBean("stripeWebhookSecurity");
                });
    }

    @Test
    void onlyConstructsAnAdapterWhenOptedInAndUsingATestKey() {
        var sandbox = contextRunner.withPropertyValues(
                "spring.profiles.active=stripe-sandbox",
                "delivery.payments.stripe.mode=test",
                "delivery.payments.stripe.webhook-secret=whsec_fixture",
                "delivery.payments.stripe.account-id=acct_fixture",
                "delivery.payments.stripe.return-base-url=https://return.example.test/checkout");

        sandbox.withPropertyValues("delivery.payments.stripe.api-key=sk_test_fixture")
                .run(context -> assertThat(context).hasSingleBean(StripeCheckoutAdapter.class));
        sandbox.withPropertyValues("delivery.payments.stripe.api-key=sk_live_fixture")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasRootCauseMessage("Stripe requiere una clave de API de test."));
    }
}
