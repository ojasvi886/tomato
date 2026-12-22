package com.tomato.live.api;

import com.fasterxml.jackson.annotation.JsonProperty;

/** The single JSON envelope used for API errors. */
public record ApiErrorResponse(ErrorDetail error) {

    public static ApiErrorResponse of(String code, String message, String requestId) {
        return new ApiErrorResponse(new ErrorDetail(code, message, requestId));
    }

    public record ErrorDetail(
            String code,
            String message,
            @JsonProperty("request_id") String requestId) {
    }
}
