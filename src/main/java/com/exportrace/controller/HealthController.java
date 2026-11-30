package com.exportrace.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.Map;

@RestController
@RequestMapping("/api/health")
public class HealthController {

    private final DataSource dataSource;

    public HealthController(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @GetMapping
    public ResponseEntity<?> healthCheck() {
        String dbEngine = "PostgreSQL";
        try (Connection conn = dataSource.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            String version = conn.getMetaData().getDatabaseProductVersion();
            if (product != null) {
                dbEngine = product + (version != null ? " (" + version + ")" : "");
            }
        } catch (Exception ignored) {
        }
        return ResponseEntity.ok(Map.of(
                "status", "UP",
                "system", "ExporTrace Spring Boot REST API",
                "database", dbEngine,
                "timestamp", LocalDateTime.now().toString()
        ));
    }
}
