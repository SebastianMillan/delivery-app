package com.deliverysl.luxurydelivery.payment;

import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentLink;
import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentPort;
import com.deliverysl.luxurydelivery.order.service.CheckoutRefundPort;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

import java.time.InstantSource;

@Configuration(proxyBeanMethods = false)
@Profile(StripeDurableConfiguration.PROFILES)
@ConditionalOnProperty(name = "delivery.payments.stripe.mode", havingValue = "test")
@EnableScheduling
class StripeDurableConfiguration {
    static final String PROFILES = "postgres & stripe-sandbox & !production & !prod";

    @Bean
    StripePaymentStore stripePaymentStore(JdbcClient jdbc) {
        return new StripePaymentStore(jdbc);
    }

    @Bean
    CheckoutPaymentLink stripePaymentLink(StripePaymentStore store, StripeCheckoutAdapter stripe,
                                          CheckoutPaymentPort orders, InstantSource time) {
        return new StripePaymentLink(store, stripe.accountId(), orders, time);
    }

    @Bean
    StripeCheckoutWorker stripeCheckoutWorker(StripePaymentStore store, StripeCheckoutAdapter stripe,
                                              CheckoutPaymentPort orders, InstantSource time) {
        return new StripeCheckoutWorker(store, stripe, orders, time);
    }

    @Bean
    StripeRefundWorker stripeRefundWorker(JdbcClient jdbc, StripeCheckoutAdapter stripe,
                                         CheckoutRefundPort orders, InstantSource time) {
        return new StripeRefundWorker(new StripeRefundStore(jdbc), stripe, orders, time);
    }

    @Bean
    @Order(1)
    SecurityFilterChain stripeWebhookSecurity(HttpSecurity http) throws Exception {
        return http
                .securityMatcher(PathPatternRequestMatcher.withDefaults()
                        .matcher(HttpMethod.POST, StripeWebhookController.PATH))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .build();
    }
}
