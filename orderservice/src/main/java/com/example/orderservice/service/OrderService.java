package com.example.orderservice.service;

import com.example.bookingservice.event.BookingEvent;
import com.example.orderservice.entity.Customer;
import com.example.orderservice.exception.OrderNotFoundException;
import com.example.orderservice.exception.UserNotFoundException;
import com.example.orderservice.repository.CustomerRepository;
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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
public class OrderService {
    private final OrderRepository orderRepository;
    private final InventoryServiceClient inventoryServiceClient;
    private final CustomerRepository customerRepository;

    @Autowired
    public OrderService(OrderRepository orderRepository
    , InventoryServiceClient inventoryServiceClient, CustomerRepository customerRepository) {
        this.orderRepository = orderRepository;
        this.inventoryServiceClient = inventoryServiceClient;
        this.customerRepository = customerRepository;
    }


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

        // Update inventory BEFORE persisting order so no MySQL FK lock is held across the HTTP call
        ResponseEntity<Void> res = inventoryServiceClient.updateEventCapacity(bookingevent.getEventId(), bookingevent.getTicketCount());
        if (res == null || !res.getStatusCode().is2xxSuccessful()) {
            throw new RuntimeException("Failed to update inventory capacity for eventId " + bookingevent.getEventId());
        }

        Order order = createOrder(bookingevent);
        try {
            orderRepository.saveAndFlush(order);
        } catch (Exception e) {
            log.error("Failed to save order for eventId {}, compensating inventory restore", bookingevent.getEventId(), e);
            inventoryServiceClient.restoreEventCapacity(bookingevent.getEventId(), bookingevent.getTicketCount());
            throw e;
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
    public List<OrderResponse> getAllOrder(String userEmail) {
        Customer customer = customerRepository.findByEmail(userEmail)
                .orElseThrow(UserNotFoundException::new);
        List<Order> orderR = orderRepository.findAllByCustomerId(customer.getId());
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
    public void cancelOrder(Long orderId, String userEmail) {
        Order order = orderRepository.findById(orderId).orElseThrow(OrderNotFoundException::new);
        Customer customer = customerRepository.findByEmail(userEmail)
                .orElseThrow(UserNotFoundException::new);
        if (!customer.getId().equals(order.getCustomerId())) {
            throw new IllegalStateException("You do not have permission to cancel this order");
        }
        Long eventId = order.getEventId();
        Long ticketCount = order.getTicketCount();
        if (!"PENDING".equals(order.getStatus())) {
            throw new IllegalStateException("Cannot cancel a paid order");
        }
        // Restore inventory BEFORE deleting order so no MySQL lock is held across the HTTP call
        ResponseEntity<Void> res = inventoryServiceClient.restoreEventCapacity(eventId, ticketCount);
        if (res == null || !res.getStatusCode().is2xxSuccessful()) {
            throw new RuntimeException("restore inventory for eventId " + eventId);
        }
        orderRepository.delete(order);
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

    public Order getOrderByIdForUser(Long orderId, String userEmail) {
        Order order = orderRepository.findById(orderId).orElseThrow(OrderNotFoundException::new);
        Customer customer = customerRepository.findByEmail(userEmail)
                .orElseThrow(UserNotFoundException::new);
        if (!customer.getId().equals(order.getCustomerId())) {
            throw new IllegalStateException("You do not have permission to access this order");
        }
        return order;
    }

    @DltHandler
    public void onDeadLetter(BookingEvent payload, @Header("kafka_receivedTopic") String topic) {
        log.error("DLT received from topic {}: failed to process BookingEvent {}", topic, payload);
    }
    @Scheduled(fixedRate = 60000)
    public void expireUnpaidOrders() {
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(15);
        List<Order> listOrder = orderRepository.findByStatusAndPlacedAtBefore("PENDING",cutoff);
        for(Order order:listOrder) {
        try {
            ResponseEntity<Void> res = inventoryServiceClient.restoreEventCapacity(order.getEventId(), order.getTicketCount());
                    if(res.getStatusCode().is2xxSuccessful()) {
                        order.setStatus("EXPIRED");
                        orderRepository.save(order);

                        log.info("Expired unpaid order {} and restored {} tickets for eventId {}",
                                order.getId(), order.getTicketCount(), order.getEventId());
                    }

        }catch (Exception e) {
            log.error("Failed to expire unpaid order {}", order.getId(), e);
        }
        }
    }
}
