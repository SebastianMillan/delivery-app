package com.deliverysl.luxurydelivery.security;

import com.deliverysl.luxurydelivery.catalog.controller.CustomerCatalogController;
import com.deliverysl.luxurydelivery.catalog.controller.PublicCatalogController;
import com.deliverysl.luxurydelivery.health.controller.HealthController;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtAuthenticationFilter;
import com.deliverysl.luxurydelivery.security.oauth2.MobileResourceServer;
import com.deliverysl.luxurydelivery.user.controller.BrowserSessionController;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementPortType;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = true)
@RequiredArgsConstructor
public class SecurityConfig {

    private static final String[] CATALOG_PATHS = {
            "/product/**", "/food/**", "/drink/**", "/allergen/**", "/category/**", "/type/**", "/restaurant/**"
    };

    private final JwtAccessDeniedHandler jwtAccessDeniedHandler;
    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint;

    @Value("${app.web.origin:http://localhost:4200}")
    private String webOrigin;

    @Value("${app.customer.web-origin:http://localhost:4300}")
    private String customerWebOrigin;

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration) throws Exception {
        return configuration.getAuthenticationManager();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration browser = new CorsConfiguration();
        browser.setAllowedOrigins(List.of(webOrigin, customerWebOrigin));
        browser.setAllowCredentials(true);
        browser.setAllowedHeaders(List.of("Content-Type", "X-Session-Request"));
        browser.setAllowedMethods(List.of("POST", "OPTIONS"));

        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOriginPatterns(List.of("*"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS", "HEAD"));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration(BrowserSessionController.PATH + "/**", browser);
        source.registerCorsConfiguration("/**",configuration);
        return source;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectProvider<MobileResourceServer> mobile,
                                                   Environment environment) throws Exception {
        boolean separateManagementPort = ManagementPortType.get(environment) == ManagementPortType.DIFFERENT;
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(csrf -> csrf.ignoringRequestMatchers("/**"))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(jwtAuthenticationEntryPoint)
                        .accessDeniedHandler(jwtAccessDeniedHandler)
                )
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(EndpointRequest.to("prometheus").withHttpMethod(HttpMethod.GET))
                        .access((authentication, request) -> new AuthorizationDecision(separateManagementPort
                                && "127.0.0.1".equals(request.getRequest().getLocalAddr())
                                && "127.0.0.1".equals(request.getRequest().getRemoteAddr())
                                && "127.0.0.1".equals(request.getRequest().getServerName())
                                && request.getRequest().getHeader(HttpHeaders.ORIGIN) == null))
                        .requestMatchers(EndpointRequest.toAnyEndpoint()).denyAll()
                        .requestMatchers(HttpMethod.GET, HealthController.LIVE, HealthController.READY).permitAll()
                        .requestMatchers(HttpMethod.GET, CustomerCatalogController.NEARBY_PATH).permitAll()
                        .requestMatchers(HttpMethod.GET, PublicCatalogController.RESTAURANTS_PATH,
                                PublicCatalogController.MENU_PATH).permitAll()
                        .requestMatchers("/cart", "/cart/**").hasRole("CLIENT")
                        .requestMatchers("/orders", "/orders/**").hasAnyRole("CLIENT", "EMPLOYEE", "RIDER", "ADMIN")
                        .requestMatchers("/admin/**", "/usuario/**", "/client/**", "/employee/**", "/rider/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, CATALOG_PATHS).hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, CATALOG_PATHS).hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, CATALOG_PATHS).hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, CATALOG_PATHS).hasRole("ADMIN")
                        .requestMatchers("/auth/**", "/swagger-ui/**", "/api-docs/**", "/h2-console/**", "/error", "/refreshtoken").permitAll()
                        .anyRequest().authenticated()
                )
                .headers(headers -> headers.frameOptions(HeadersConfigurer.FrameOptionsConfig::disable));

        MobileResourceServer resourceServer = mobile.getIfAvailable();
        if (resourceServer == null) {
            http.addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        } else {
            resourceServer.configure(http, jwtAuthenticationEntryPoint);
            http.addFilterAfter(jwtAuthenticationFilter, BearerTokenAuthenticationFilter.class);
        }
        return http.build();
    }


}
