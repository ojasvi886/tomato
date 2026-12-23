package com.tomato.live.riders;

import com.tomato.live.riders.RiderLocationDtos.LocationRequest;
import com.tomato.live.riders.RiderLocationDtos.LocationResponse;
import com.tomato.live.riders.RiderLocationDtos.OffersResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders/{riderId}")
public class RiderController {

    private final RiderLocationService locationService;
    private final DispatchService dispatchService;

    public RiderController(RiderLocationService locationService, DispatchService dispatchService) {
        this.locationService = locationService;
        this.dispatchService = dispatchService;
    }

    @PostMapping("/location")
    @PreAuthorize("hasRole('RIDER')")
    @ResponseStatus(HttpStatus.OK)
    public LocationResponse updateLocation(@PathVariable UUID riderId, @Valid @RequestBody LocationRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return locationService.update(riderId, UUID.fromString(jwt.getSubject()),
                jwt.getClaimAsString("role"), request.lat(), request.lng());
    }

    @GetMapping("/offers")
    @PreAuthorize("hasRole('RIDER')")
    public OffersResponse offers(@PathVariable UUID riderId, @AuthenticationPrincipal Jwt jwt) {
        if (!riderId.equals(UUID.fromString(jwt.getSubject()))) {
            throw new com.tomato.live.api.ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "Rider token must match the path rider");
        }
        return dispatchService.getOffers(riderId);
    }

    @PostMapping("/offers/{offerId}/accept")
    @PreAuthorize("hasRole('RIDER')")
    @ResponseStatus(HttpStatus.OK)
    public java.util.Map<String, String> accept(@PathVariable UUID riderId, @PathVariable UUID offerId,
            @AuthenticationPrincipal Jwt jwt) {
        if (!riderId.equals(UUID.fromString(jwt.getSubject()))) {
            throw new com.tomato.live.api.ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "Rider token must match the path rider");
        }
        dispatchService.accept(riderId, offerId);
        return java.util.Map.of("status", "ACCEPTED");
    }
}
