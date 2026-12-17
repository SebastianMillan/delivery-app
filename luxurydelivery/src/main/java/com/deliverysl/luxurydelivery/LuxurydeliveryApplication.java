package com.deliverysl.luxurydelivery;

import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.time.InstantSource;

@SpringBootApplication
@SecurityScheme(name = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
public class LuxurydeliveryApplication {

	public static void main(String[] args) {
		SpringApplication.run(LuxurydeliveryApplication.class, args);
	}

	@Bean
	InstantSource checkoutTime() {
		return InstantSource.system();
	}

}
