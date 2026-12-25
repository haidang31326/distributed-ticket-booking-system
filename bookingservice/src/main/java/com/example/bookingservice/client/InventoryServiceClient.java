package com.example.bookingservice.client;

import com.example.bookingservice.exception.InventoryServiceUnavailableException;
import com.example.bookingservice.response.InventoryResponse;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;




@Service
@Slf4j
public class InventoryServiceClient {

    private final RestClient restClient;
    @Autowired
    public InventoryServiceClient(RestClient restClient) {
        this.restClient=restClient;
    }



    @CircuitBreaker(name = "inventoryService", fallbackMethod = "fallbackGetInventory")
    public InventoryResponse getInventory(Long eventId) {
        return restClient.get().uri("/event/{id}", eventId).retrieve().body(InventoryResponse.class);
    }

    public InventoryResponse fallbackGetInventory(Long eventId, Throwable throwable) {
        log.warn("Circuit Breaker OPEN: Inventory Service unavailable for eventId {}. Reason: {}", eventId, throwable.getMessage());
        throw new InventoryServiceUnavailableException(throwable.getMessage(),throwable);
    }
}
