package com.vehicleinventory.vehicle.infrastructure.configuration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;

@Configuration
public class InventorySecurityConfiguration {
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final String MODELS = "/api/v1/vehicle-models";
    private static final String UNITS = "/api/v1/vehicle-units";

    @Bean
    SecurityFilterChain inventorySecurity(HttpSecurity http) throws Exception {
        var authentication = new JwtAuthenticationConverter();
        var roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("roles");
        roles.setAuthorityPrefix("ROLE_");
        authentication.setJwtGrantedAuthoritiesConverter(roles);

        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers(HttpMethod.POST, MODELS, UNITS).hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, UNITS + "/*").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, MODELS, MODELS + "/*", UNITS, UNITS + "/*")
                        .hasAnyRole("ADMIN", "CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/docs/inventory/swagger-ui.html",
                                "/docs/inventory/swagger-ui/**", "/docs/inventory/v3/api-docs/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(server -> server.jwt(jwt -> jwt.jwtAuthenticationConverter(authentication)))
                .build();
    }

    @Bean
    @Profile("prod")
    JwtDecoder productionJwtDecoder(@Value("${inventory.auth.issuer}") String issuer,
                                @Value("${inventory.auth.audience}") String clientId,
                                @Value("${inventory.auth.jwks-uri}") String jwksUri) {
        var decoder = NimbusJwtDecoder.withJwkSetUri(jwksUri).build();
        return configureValidation(decoder, issuer, clientId);
    }

    @Bean
    @Profile("local")
    JwtDecoder localInventoryJwtDecoder(@Value("${inventory.local.jwt-secret:}") String secret) {
        var bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (secret.isEmpty()) {
            bytes = new byte[32];
            SECURE_RANDOM.nextBytes(bytes);
        } else if (bytes.length < 32) {
            throw new IllegalArgumentException("AUTH_LOCAL_JWT_SECRET must contain at least 32 UTF-8 bytes.");
        }
        return configureValidation(NimbusJwtDecoder.withSecretKey(new SecretKeySpec(bytes, "HmacSHA256")).build(),
                "http://localhost/ourcar-register-local", "ourcar-register-local");
    }

    private JwtDecoder configureValidation(NimbusJwtDecoder decoder, String issuer, String clientId) {
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<Jwt>(
                JwtValidators.createDefaultWithIssuer(issuer),
                new JwtClaimValidator<String>("token_use", "access"::equals),
                new JwtClaimValidator<String>("client_id", clientId::equals),
                new JwtClaimValidator<java.util.List<String>>("aud", audience -> audience != null && audience.contains(clientId)),
                new JwtClaimValidator<String>("sub", subject -> subject != null && !subject.isBlank()),
                new JwtClaimValidator<Instant>("exp", expiration -> expiration != null)));
        return decoder;
    }
}
