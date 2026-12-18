package com.example.orderservice.client;

import com.example.orderservice.config.RestClientConfig;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;

@Service
@Slf4j
public class InventoryServiceClient {

    private final RestClient restClientConfig;

    public InventoryServiceClient(RestClient restClientConfig) {
        this.restClientConfig=restClientConfig;
    }

    @CircuitBreaker(name = "inventoryService", fallbackMethod = "fallbackUpdateEventCapacity")
    public ResponseEntity<Void> updateEventCapacity(Long eventId, Long ticketCount) {
        return restClientConfig.put().uri("/event/{id}/capacity/{count}", eventId, ticketCount).retrieve().
                toBodilessEntity();
    }

    public ResponseEntity<Void> fallbackUpdateEventCapacity(Long eventId, Long ticketCount, Throwable throwable) {
        log.warn("Circuit Breaker OPEN: Failed to update inventory capacity for eventId {}. Reason: {}", eventId, throwable.getMessage());
        return ResponseEntity.status(503).build();
    }

    @CircuitBreaker(name = "inventoryService", fallbackMethod = "fallbackRestoreEventCapacity")
    public ResponseEntity<Void> restoreEventCapacity(Long eventId, Long ticketCount) {
        return restClientConfig.put().uri("/event/{id}/capacity/{count}", eventId, ticketCount).retrieve().
                toBodilessEntity();
    }

    public ResponseEntity<Void> fallbackRestoreEventCapacity(Long eventId, Long ticketCount, Throwable throwable) {
        log.warn("Circuit Breaker OPEN: Failed to restore inventory capacity for eventId {}. Reason: {}", eventId, throwable.getMessage());
        return ResponseEntity.status(503).build();
    }
}
