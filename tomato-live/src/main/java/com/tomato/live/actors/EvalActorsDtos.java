package com.tomato.live.actors;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

public final class EvalActorsDtos {

    private EvalActorsDtos() {
    }

    public record CreateRequest(
            @Min(0) @Max(500) int riders,
            @Min(0) @Max(500) int restaurants,
            @Min(0) @Max(500) int customers,
            @NotNull @Valid Near near,
            @JsonProperty("rider_capacity") @Min(1) @Max(20) int riderCapacity) {
    }

    public record Near(
            @DecimalMin("-90.0") @DecimalMax("90.0") double lat,
            @DecimalMin("-180.0") @DecimalMax("180.0") double lng) {
    }

    public record RiderToken(UUID id, String token, int capacity) {
    }

    public record ActorToken(UUID id, String token) {
    }

    public record CreateResponse(
            List<RiderToken> riders,
            List<ActorToken> restaurants,
            List<ActorToken> customers) {
    }
}
