package com.example.orderservice.service;

import com.example.bookingservice.event.BookingEvent;
import com.example.orderservice.exception.OrderNotFoundException;
import com.example.orderservice.response.OrderResponse;
import com.example.orderservice.client.InventoryServiceClient;
import com.example.orderservice.entity.Order;
import com.example.orderservice.repository.OrderRepository;
import jakarta.transaction.Transactional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.http.ResponseEntity;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
public class OrderService {
    private final OrderRepository orderRepository;
    private final InventoryServiceClient inventoryServiceClient;

    @Autowired
    public OrderService(OrderRepository orderRepository
    , InventoryServiceClient inventoryServiceClient) {
        this.orderRepository = orderRepository;
        this.inventoryServiceClient = inventoryServiceClient;
    }


    @Transactional
    @KafkaListener(topics = "booking", groupId = "order-service")
    @RetryableTopic(
            attempts = "4",
            backoff = @Backoff(delay = 2000, multiplier = 2.0),
            dltTopicSuffix = ".DLT"
    )
    public void orderEvent(BookingEvent bookingevent) {

        log.info("Received Order Event: {}", bookingevent);

        // Idempotent Consumer Pattern: Ignore duplicate event processing
        boolean isDuplicate = bookingevent.getEventUuid() != null && orderRepository.existsByEventUuid(bookingevent.getEventUuid());
        if (isDuplicate) {
            log.warn("Idempotent Consumer: Duplicate BookingEvent detected with eventUuid {}. Skipping!",
                    bookingevent.getEventUuid());
            return;
        }

        Order order = createOrder(bookingevent);
        orderRepository.saveAndFlush(order);
        ResponseEntity<Void> res = inventoryServiceClient.updateEventCapacity(bookingevent.getEventId(), bookingevent.getTicketCount());
        if(res == null || !res.getStatusCode().is2xxSuccessful()) {
            throw new RuntimeException("Failed to update");
        }
        log.info("Inventory updated for eventId {} after booking {} tickets", order.getEventId(), order.getTicketCount());
    }

    public Order createOrder(BookingEvent bookingevent) {
        return Order.builder()
                .customerId(bookingevent.getUserId())
                .eventId(bookingevent.getEventId())
                .eventUuid(bookingevent.getEventUuid())
                .ticketCount(bookingevent.getTicketCount())
                .totalPrice(bookingevent.getTotalPrice())
                .status("PENDING")
                .build();
    }
    public List<OrderResponse> getAllOrder(Long CustomerID) {
        List<Order> orderR = orderRepository.findAllByCustomerId(CustomerID);
        return orderR.stream().map(order ->  OrderResponse.builder()
                .id(order.getId())
                .customerId(order.getCustomerId())
                .eventId(order.getEventId())
                .ticketCount(order.getTicketCount())
                .totalPrice(order.getTotalPrice())
                .placedAt(order.getPlacedAt())
                .status(order.getStatus())
                .build()).toList(
        );
    }
    @Transactional
    public void cancelOrder(Long orderId) {
        Order order = orderRepository.findById(orderId).orElseThrow(OrderNotFoundException::new);
        Long eventId = order.getEventId();
        Long ticketCount = order.getTicketCount();
        if("PAID".equals(order.getStatus())) {
            throw new IllegalStateException();
        }
        orderRepository.delete(order);
        ResponseEntity<Void> res = inventoryServiceClient.restoreEventCapacity(eventId, ticketCount);
        if(res == null || !res.getStatusCode().is2xxSuccessful()) {
            throw new RuntimeException("restore inventory for eventId" + eventId);
        }
        log.info("Canceled order {} and restored {} tickets for eventId {}", orderId, ticketCount, eventId);
    }
    @Transactional
    public void markOrderAsPaid(Long orderId) {
        Order order = orderRepository.findById(orderId).orElseThrow(OrderNotFoundException::new);
        if("PAID".equals(order.getStatus())) {
            log.info("order is Paid");
            return;
        }
        order.setStatus("PAID");
        orderRepository.save(order);
    }
    public Order getOrderById(Long orderId) {
        return orderRepository.findById(orderId).orElseThrow(OrderNotFoundException::new);
    }

    @DltHandler
    public void onDeadLetter(BookingEvent payload, @Header("kafka_receivedTopic") String topic) {
        log.error("DLT received from topic {}: failed to process BookingEvent {}", topic, payload);
    }

}
