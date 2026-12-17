package com.deliverysl.luxurydelivery.health.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

@RestController
@RequiredArgsConstructor
public class HealthController {

    public static final String LIVE = "/healthz/live";
    public static final String READY = "/healthz/ready";

    private final DataSource dataSource;

    @GetMapping(LIVE)
    public ResponseEntity<Void> live() {
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping(READY)
    public ResponseEntity<Void> ready() {
        try (Connection connection = dataSource.getConnection()) {
            if (connection.isValid(2)) {
                return live();
            }
        } catch (SQLException ignored) {
            // Return a generic status without exposing connection details.
        }
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .cacheControl(CacheControl.noStore()).build();
    }
}
