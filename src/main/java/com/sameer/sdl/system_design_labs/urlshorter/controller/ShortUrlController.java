package com.sameer.sdl.system_design_labs.urlshorter.controller;

import com.sameer.sdl.system_design_labs.urlshorter.dtos.CreateShortUrlRequest;
import com.sameer.sdl.system_design_labs.urlshorter.dtos.CreateShortUrlResponse;
import com.sameer.sdl.system_design_labs.urlshorter.service.ShortUrlService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;


@RestController
public class ShortUrlController {

    private final ShortUrlService shortUrlService;

    public ShortUrlController(ShortUrlService shortUrlService) {
        this.shortUrlService = shortUrlService;
    }

    @PostMapping("/urls")
    public ResponseEntity<CreateShortUrlResponse> create(
            @RequestBody CreateShortUrlRequest request) {
        var code = shortUrlService.create(
                request.originalUrl(), request.expiresAt());

        var shortUrl = ServletUriComponentsBuilder.fromCurrentContextPath()
                .pathSegment(code)
                .build()
                .toUri();

        return ResponseEntity.created(shortUrl)
                .body(new CreateShortUrlResponse(shortUrl.toString()));
    }

    @GetMapping("/{code}")
    public ResponseEntity<Void> redirect(@PathVariable("code") String code) {
        var originalUrl = shortUrlService.resolve(code);

        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(originalUrl))
                .build();
    }
}
