package com.vehicleinventory.vehicle.infrastructure.web;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.vehicleinventory.vehicle.core.gateway.PageResult;
import com.vehicleinventory.vehicle.infrastructure.configuration.InventorySecurityConfiguration;
import com.vehicleinventory.vehicle.interfaceadapter.controller.VehicleController;
import com.vehicleinventory.vehicle.interfaceadapter.dto.ModelData;
import com.vehicleinventory.vehicle.interfaceadapter.dto.UnitData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {VehicleModelRestController.class, VehicleUnitRestController.class})
@Import(InventorySecurityConfiguration.class)
@ActiveProfiles("local")
@TestPropertySource(properties = "inventory.local.jwt-secret=inventory-test-secret-32-bytes-long")
class InventoryAuthorizationTest {
    private static final String SECRET = "inventory-test-secret-32-bytes-long";
    private static final String MODELS = "/api/v1/vehicle-models";
    private static final String UNITS = "/api/v1/vehicle-units";
    private static final UUID MODEL = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID UNIT = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Autowired MockMvc mvc;
    @MockitoBean VehicleController controller;

    @ParameterizedTest
    @CsvSource({"ADMIN,201,200,200", "CUSTOMER,403,403,200", "ANONYMOUS,401,401,401", "OTHER,403,403,403"})
    void authorizesCatalogOperations(String group, int createStatus, int editStatus, int readStatus) throws Exception {
        //arrange
        var unit = new UnitData(UNIT, MODEL, "ABC1234", "ABC-1234", "Azul", BigDecimal.TEN,
                "AVAILABLE", 0, null, null, null);
        when(controller.register(any(VehicleController.CreateModel.class))).thenReturn(
                new ModelData(MODEL, "Toyota", "Corolla", 2025));
        when(controller.register(any(VehicleController.CreateUnit.class))).thenReturn(unit);
        when(controller.edit(any())).thenReturn(unit);
        when(controller.units(eq(0), eq(20), isNull(), isNull(), any())).thenReturn(new PageResult<>(List.of(), 0, 20, 0));
        var model = post(MODELS).contentType(APPLICATION_JSON)
                .content("{\"brand\":\"Toyota\",\"model\":\"Corolla\",\"year\":2025}");
        var create = post(UNITS).contentType(APPLICATION_JSON)
                .content("{\"modelId\":\"%s\",\"licensePlate\":\"ABC1234\",\"color\":\"Azul\",\"price\":10}".formatted(MODEL));
        var edit = patch(UNITS + "/" + UNIT).contentType(APPLICATION_JSON).content("{\"color\":\"Azul\"}");
        var available = get(UNITS).param("status", "AVAILABLE");
        var sold = get(UNITS).param("status", "SOLD");
        if (!group.equals("ANONYMOUS")) {
            var token = "Bearer " + token(SECRET, group, "access", "ourcar-register-local");
            for (var request : List.of(model, create, edit, available, sold)) {
                request.header(HttpHeaders.AUTHORIZATION, token);
            }
        }

        //act
        var modelResult = mvc.perform(model);
        var createResult = mvc.perform(create);
        var editResult = mvc.perform(edit);
        var availableResult = mvc.perform(available);
        var soldResult = mvc.perform(sold);

        //assert
        modelResult.andExpect(status().is(createStatus));
        createResult.andExpect(status().is(createStatus));
        editResult.andExpect(status().is(editStatus));
        availableResult.andExpect(status().is(readStatus));
        soldResult.andExpect(status().is(readStatus));
    }

    @Test
    void rejectsIdTokensOtherClientsAndUntrustedSignatures() throws Exception {
        //arrange
        var id = token(SECRET, "ADMIN", "id", "ourcar-register-local");
        var wrongClient = token(SECRET, "ADMIN", "access", "different-client");
        var wrongKey = token("untrusted-test-secret-32-bytes-long", "ADMIN", "access", "ourcar-register-local");

        //act
        var idResult = mvc.perform(get(UNITS).header(HttpHeaders.AUTHORIZATION, "Bearer " + id));
        var wrongClientResult = mvc.perform(get(UNITS).header(HttpHeaders.AUTHORIZATION, "Bearer " + wrongClient));
        var wrongKeyResult = mvc.perform(get(UNITS).header(HttpHeaders.AUTHORIZATION, "Bearer " + wrongKey));

        //assert
        idResult.andExpect(status().isUnauthorized());
        wrongClientResult.andExpect(status().isUnauthorized());
        wrongKeyResult.andExpect(status().isUnauthorized());
    }

    private String token(String secret, String group, String use, String client) {
        var encoder = new NimbusJwtEncoder(new ImmutableSecret<>(secret.getBytes(StandardCharsets.UTF_8)));
        var claims = JwtClaimsSet.builder().issuer("http://localhost/ourcar-register-local").subject("test-user")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(120))
                .audience(List.of(client)).claim("client_id", client).claim("token_use", use).claim("roles", List.of(group)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
}
