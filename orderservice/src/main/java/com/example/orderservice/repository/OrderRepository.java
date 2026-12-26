package com.example.orderservice.repository;

import com.example.orderservice.response.OrderResponse;
import com.example.orderservice.entity.Order;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface OrderRepository extends JpaRepository<Order, Long> {
    List<Order> findAllByCustomerId(Long CustomerId);
    List<Order> findByStatusAndPlacedAtBefore(String status, LocalDateTime placeAt);
    boolean existsByEventUuid(String Uuid);
}
