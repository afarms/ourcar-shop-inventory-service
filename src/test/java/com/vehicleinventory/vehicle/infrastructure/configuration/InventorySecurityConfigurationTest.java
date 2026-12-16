package com.vehicleinventory.vehicle.infrastructure.configuration;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InventorySecurityConfigurationTest {
    private final InventorySecurityConfiguration configuration = new InventorySecurityConfiguration();

    @Test
    void emptyLocalSecretDoesNotTrustTokensSignedWithTheConfiguredKey() {
        var secret = "inventory-test-secret-32-bytes-long";
        var encoder = new NimbusJwtEncoder(new ImmutableSecret<>(secret.getBytes(StandardCharsets.UTF_8)));
        var claims = JwtClaimsSet.builder()
                .issuer("http://localhost/ourcar-register-local")
                .subject("buyer")
                .audience(List.of("ourcar-register-local"))
                .claim("client_id", "ourcar-register-local")
                .claim("token_use", "access")
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        var token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();

        var configured = configuration.localInventoryJwtDecoder(secret);
        var ephemeral = configuration.localInventoryJwtDecoder("");

        assertEquals("buyer", configured.decode(token).getSubject());
        assertThrows(BadJwtException.class, () -> ephemeral.decode(token));
    }

    @Test
    void rejectsNonEmptyLocalSecretShorterThan32Bytes() {
        assertThrows(IllegalArgumentException.class,
                () -> configuration.localInventoryJwtDecoder("too-short"));
    }
}
