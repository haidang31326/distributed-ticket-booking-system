package com.example.bookingservice.repository;

import com.example.bookingservice.entity.OutboxEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface OutboxRepository extends JpaRepository<OutboxEvent, Long> {
    List<OutboxEvent> findByStatus(String status);
    List<OutboxEvent> findTop50ByStatusOrderByCreatedAtAsc(String status);
}
