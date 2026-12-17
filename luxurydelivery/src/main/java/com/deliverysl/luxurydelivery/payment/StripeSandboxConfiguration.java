package com.deliverysl.luxurydelivery.payment;

import com.stripe.StripeClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.net.URI;
import java.time.Clock;

@Configuration(proxyBeanMethods = false)
@Profile("stripe-sandbox & !production & !prod")
@ConditionalOnProperty(name = "delivery.payments.stripe.mode", havingValue = "test")
class StripeSandboxConfiguration {
    @Bean
    StripeCheckoutAdapter stripeCheckoutAdapter(
            @Value("${delivery.payments.stripe.api-key}") String apiKey,
            @Value("${delivery.payments.stripe.webhook-secret}") String webhookSecret,
            @Value("${delivery.payments.stripe.account-id}") String accountId,
            @Value("${delivery.payments.stripe.return-base-url}") URI returnBaseUrl) {
        if (!apiKey.matches("(sk|rk)_test_[a-zA-Z0-9]+")) {
            throw new IllegalArgumentException("Stripe requiere una clave de API de test.");
        }
        var client = StripeClient.builder()
                .setApiKey(apiKey)
                .setConnectTimeout(5_000)
                .setReadTimeout(10_000)
                .setMaxNetworkRetries(0)
                .build();
        return new StripeCheckoutAdapter(client, accountId, webhookSecret, returnBaseUrl, Clock.systemUTC());
    }
}
