package com.sameer.sdl.system_design_labs.urlshorter.dtos;

import com.fasterxml.jackson.annotation.JsonProperty;

public record CreateShortUrlResponse(@JsonProperty("short_url") String short_url) {
}
