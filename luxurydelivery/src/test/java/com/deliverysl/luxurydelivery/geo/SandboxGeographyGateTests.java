package com.deliverysl.luxurydelivery.geo;

import com.deliverysl.luxurydelivery.geo.controller.VerifiedAddressController;
import com.deliverysl.luxurydelivery.geo.repository.VerifiedAddressRepository;
import com.deliverysl.luxurydelivery.geo.service.SandboxVerifiedAddresses;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class SandboxGeographyGateTests {

    @ParameterizedTest
    @ValueSource(strings = {"demo", "postgres", "geo-sandbox"})
    void requiresBothPostgresAndTheExplicitSandboxProfile(String profile) {
        new ApplicationContextRunner()
                .withPropertyValues("spring.profiles.active=" + profile)
                .withUserConfiguration(VerifiedAddressController.class, SandboxVerifiedAddresses.class,
                        VerifiedAddressRepository.class)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(VerifiedAddressController.class);
                    assertThat(context).doesNotHaveBean(VerifiedAddressResolver.class);
                    assertThat(context).doesNotHaveBean(VerifiedAddressRepository.class);
                });
    }
}
