package com.vehicleinventory.vehicle.infrastructure.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vehicleinventory.vehicle.core.entity.VehicleUnit.Reservation;
import com.vehicleinventory.vehicle.core.usecase.inputport.InventoryCommand;
import com.vehicleinventory.vehicle.core.usecase.inputport.InventoryCommand.Action;
import com.vehicleinventory.vehicle.core.usecase.inputport.InventoryEvent;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.regex.Pattern;

@Component
public class InventoryEnvelopeCodec {
    private static final Pattern UTC_TIMESTAMP = Pattern.compile(
            "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]+)?(?:Z|[+-]00:00)");
    private final ObjectMapper json;

    public InventoryEnvelopeCodec(ObjectMapper json) {
        this.json = json;
    }

    public InventoryCommand read(String body) {
        try {
            JsonNode message = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(body);
            if (message == null || !message.isObject() || positiveInteger(message, "schemaVersion") != 1
                    || !"ourcar-shop-orchestrator".equals(string(message, "source"))
                    || !isUtcTimestamp(string(message, "timestamp"))) {
                throw invalid();
            }
            var action = Action.valueOf(string(message, "commandType"));
            var payload = message.path("payload");
            if (!payload.isObject()) {
                throw invalid();
            }
            return new InventoryCommand(uuid(message, "messageId"), uuid(message, "correlationId"),
                    new Reservation(uuid(message, "sagaId"), uuid(payload, "orderId")), uuid(payload, "vehicleUnitId"),
                    positiveInteger(message, "sagaVersion"), action,
                    action == Action.ReleaseReservation && releaseSoldUnit(payload));
        } catch (JsonProcessingException | DateTimeParseException | IllegalArgumentException exception) {
            throw invalid();
        }
    }

    public String write(InventoryCommand command, InventoryEvent event) {
        var message = json.createObjectNode()
                .put("schemaVersion", 1)
                .put("messageId", UUID.randomUUID().toString())
                .put("sagaId", command.owner().sagaId().toString())
                .put("correlationId", command.correlationId().toString())
                .put("source", "ourcar-shop-inventory-service")
                .put("timestamp", Instant.now().toString())
                .put("sagaVersion", command.version());
        var payload = message.putObject("payload").put("orderId", command.owner().orderId().toString());
        switch (event) {
            case InventoryEvent.Reserved reserved -> {
                message.put("commandType", "VehicleReserved");
                payload.put("vehicleUnitId", command.unitId().toString())
                        .put("amount", reserved.price().value().toPlainString()).put("currency", "BRL");
            }
            case InventoryEvent.Unavailable unavailable -> {
                message.put("commandType", "VehicleUnavailable");
                payload.put("vehicleUnitId", command.unitId().toString()).put("reason", unavailable.reason().name());
            }
            case InventoryEvent.Applied applied -> {
                message.put("commandType", "SagaActionApplied");
                payload.put("appliedMessageId", command.messageId().toString())
                        .put("action", command.action().name()).put("result", applied.result().name());
            }
        }
        return message.toString();
    }

    private boolean isUtcTimestamp(String text) {
        return UTC_TIMESTAMP.matcher(text).matches() && OffsetDateTime.parse(text).getOffset().equals(ZoneOffset.UTC);
    }

    private boolean releaseSoldUnit(JsonNode payload) {
        var releaseSold = payload.path("releaseSoldUnit");
        var reason = string(payload, "reason");
        return switch (reason) {
            case "CUSTOMER_CANCELED", "PAYMENT_DECLINED", "PAYMENT_EXPIRED" -> {
                if (!releaseSold.isBoolean() || (releaseSold.booleanValue() && !"CUSTOMER_CANCELED".equals(reason))) {
                    throw invalid();
                }
                yield releaseSold.booleanValue();
            }
            default -> throw invalid();
        };
    }

    private long positiveInteger(JsonNode node, String field) {
        var value = node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 1) {
            throw invalid();
        }
        return value.longValue();
    }

    private UUID uuid(JsonNode node, String field) {
        var text = string(node, field);
        var id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) {
            throw invalid();
        }
        return id;
    }

    private String string(JsonNode node, String field) {
        var value = node.path(field);
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw invalid();
        }
        return value.textValue();
    }

    private IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid inventory command envelope.");
    }
}
