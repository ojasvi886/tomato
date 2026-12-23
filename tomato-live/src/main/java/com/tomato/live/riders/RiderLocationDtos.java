package com.tomato.live.riders;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

public final class RiderLocationDtos {

    private RiderLocationDtos() {}

    public record LocationRequest(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng) {}

    public record LocationResponse(double lat, double lng, java.time.Instant timestamp) {}

    public record OfferSummary(java.util.UUID offer_id, java.util.UUID order_id,
            @com.fasterxml.jackson.annotation.JsonProperty("second_order_id") java.util.UUID secondOrderId) {}

    public record OffersResponse(java.util.List<OfferSummary> offers) {}
}
