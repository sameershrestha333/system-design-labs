package com.sameer.sdl.system_design_labs.urlshorter.dtos;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

public record CreateShortUrlRequest(
        @JsonProperty("original_url") String originalUrl,
        @JsonProperty("expires_at") Instant expiresAt
) {}
