package com.example.orderservice.service;

import com.example.bookingservice.event.BookingEvent;
import com.example.orderservice.client.InventoryServiceClient;
import com.example.orderservice.entity.Customer;
import com.example.orderservice.entity.Order;
import com.example.orderservice.repository.CustomerRepository;
import com.example.orderservice.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderServiceTest {
    private OrderRepository orderRepository;
    private InventoryServiceClient inventoryServiceClient;
    private CustomerRepository customerRepository;
    private OrderService orderService;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        inventoryServiceClient = mock(InventoryServiceClient.class);
        customerRepository = mock(CustomerRepository.class);
        orderService = new OrderService(orderRepository, inventoryServiceClient, customerRepository);
        when(inventoryServiceClient.updateEventCapacity(anyLong(), anyLong()))
                .thenReturn(ResponseEntity.ok().build());
        when(inventoryServiceClient.restoreEventCapacity(anyLong(), anyLong()))
                .thenReturn(ResponseEntity.ok().build());
    }

    @Test
    void createOrder_mapsBookingEventToOrder() {
        BookingEvent event = bookingEvent();

        Order order = orderService.createOrder(event);

        assertThat(order.getCustomerId()).isEqualTo(1L);
        assertThat(order.getEventId()).isEqualTo(2L);
        assertThat(order.getTicketCount()).isEqualTo(3L);
        assertThat(order.getTotalPrice()).isEqualByComparingTo("147.00");
    }

    @Test
    void orderEvent_savesOrderAndUpdatesInventory() {
        BookingEvent event = bookingEvent();

        orderService.orderEvent(event);

        verify(orderRepository).saveAndFlush(org.mockito.ArgumentMatchers.argThat(order ->
                order.getCustomerId().equals(1L)
                        && order.getEventId().equals(2L)
                        && order.getTicketCount().equals(3L)
                        && order.getTotalPrice().compareTo(new BigDecimal("147.00")) == 0
        ));
        verify(inventoryServiceClient).updateEventCapacity(2L, 3L);
    }

    @Test
    void cancelOrder_deletesOrderAndRestoresInventory() {
        Order order = Order.builder()
                .id(10L)
                .customerId(1L)
                .eventId(2L)
                .ticketCount(3L)
                .totalPrice(new BigDecimal("147.00"))
                .build();
        Customer customer = Customer.builder()
                .id(1L)
                .email("customer@example.com")
                .build();
        when(orderRepository.findById(10L)).thenReturn(Optional.of(order));
        when(customerRepository.findByEmail("customer@example.com")).thenReturn(Optional.of(customer));

        orderService.cancelOrder(10L, "customer@example.com");

        verify(orderRepository).delete(order);
        verify(inventoryServiceClient).restoreEventCapacity(2L, 3L);
    }

    @Test
    void cancelOrder_throwsWhenOrderBelongsToAnotherCustomer() {
        Order order = Order.builder()
                .id(10L)
                .customerId(1L)
                .eventId(2L)
                .ticketCount(3L)
                .status("PENDING")
                .build();
        Customer otherCustomer = Customer.builder()
                .id(2L)
                .email("admin@example.com")
                .build();
        when(orderRepository.findById(10L)).thenReturn(Optional.of(order));
        when(customerRepository.findByEmail("admin@example.com")).thenReturn(Optional.of(otherCustomer));

        assertThatThrownBy(() -> orderService.cancelOrder(10L, "admin@example.com"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("permission");

        verify(orderRepository, never()).delete(any());
    }

    @Test
    void getAllOrder_resolvesCustomerByEmail() {
        Customer customer = Customer.builder()
                .id(1L)
                .email("customer@example.com")
                .build();
        Order order = Order.builder()
                .id(15L)
                .customerId(1L)
                .eventId(2L)
                .ticketCount(1L)
                .totalPrice(new BigDecimal("49.00"))
                .status("PENDING")
                .build();
        when(customerRepository.findByEmail("customer@example.com")).thenReturn(Optional.of(customer));
        when(orderRepository.findAllByCustomerId(1L)).thenReturn(List.of(order));

        var responses = orderService.getAllOrder("customer@example.com");

        assertThat(responses).hasSize(1);
        assertThat(responses.get(0).getId()).isEqualTo(15L);
        verify(orderRepository).findAllByCustomerId(1L);
    }

    @Test
    void getOrderByIdForUser_throwsWhenOrderBelongsToAnotherCustomer() {
        Order order = Order.builder()
                .id(10L)
                .customerId(1L)
                .status("PENDING")
                .build();
        Customer otherCustomer = Customer.builder()
                .id(2L)
                .email("admin@example.com")
                .build();
        when(orderRepository.findById(10L)).thenReturn(Optional.of(order));
        when(customerRepository.findByEmail("admin@example.com")).thenReturn(Optional.of(otherCustomer));

        assertThatThrownBy(() -> orderService.getOrderByIdForUser(10L, "admin@example.com"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("permission");
    }

    @Test
    void markOrderAsPaid_updatesPendingOrderToPaid() {
        Order order = Order.builder()
                .id(11L)
                .status("PENDING")
                .build();
        when(orderRepository.findById(11L)).thenReturn(Optional.of(order));

        orderService.markOrderAsPaid(11L);

        assertThat(order.getStatus()).isEqualTo("PAID");
        verify(orderRepository).save(order);
    }

    @Test
    void markOrderAsPaid_skipsSaveWhenAlreadyPaid() {
        Order order = Order.builder()
                .id(12L)
                .status("PAID")
                .build();
        when(orderRepository.findById(12L)).thenReturn(Optional.of(order));

        orderService.markOrderAsPaid(12L);

        verify(orderRepository, never()).save(any());
    }

    @Test
    void expireUnpaidOrders_restoresCapacityAndMarksOrdersExpired() {
        Order expiredCandidate = Order.builder()
                .id(20L)
                .eventId(5L)
                .ticketCount(2L)
                .status("PENDING")
                .build();
        when(orderRepository.findByStatusAndPlacedAtBefore(eq("PENDING"), any(LocalDateTime.class)))
                .thenReturn(List.of(expiredCandidate));

        orderService.expireUnpaidOrders();

        assertThat(expiredCandidate.getStatus()).isEqualTo("EXPIRED");
        verify(inventoryServiceClient).restoreEventCapacity(5L, 2L);
        verify(orderRepository).save(expiredCandidate);
    }

    @Test
    void expireUnpaidOrders_continuesProcessingOtherOrdersWhenOneFails() {
        Order order1 = Order.builder()
                .id(21L)
                .eventId(5L)
                .ticketCount(1L)
                .status("PENDING")
                .build();
        Order order2 = Order.builder()
                .id(22L)
                .eventId(6L)
                .ticketCount(3L)
                .status("PENDING")
                .build();
        when(orderRepository.findByStatusAndPlacedAtBefore(eq("PENDING"), any(LocalDateTime.class)))
                .thenReturn(List.of(order1, order2));
        when(inventoryServiceClient.restoreEventCapacity(5L, 1L))
                .thenThrow(new RuntimeException("Inventory timeout"));
        when(inventoryServiceClient.restoreEventCapacity(6L, 3L))
                .thenReturn(ResponseEntity.ok().build());

        orderService.expireUnpaidOrders();

        assertThat(order1.getStatus()).isEqualTo("PENDING");
        assertThat(order2.getStatus()).isEqualTo("EXPIRED");
        verify(orderRepository, never()).save(order1);
        verify(orderRepository).save(order2);
    }

    @Test
    void cancelOrder_throwsWhenOrderAlreadyExpired() {
        Order expiredOrder = Order.builder()
                .id(30L)
                .customerId(1L)
                .eventId(2L)
                .ticketCount(2L)
                .status("EXPIRED")
                .build();
        Customer customer = Customer.builder()
                .id(1L)
                .email("customer@example.com")
                .build();
        when(orderRepository.findById(30L)).thenReturn(Optional.of(expiredOrder));
        when(customerRepository.findByEmail("customer@example.com")).thenReturn(Optional.of(customer));

        assertThatThrownBy(() -> orderService.cancelOrder(30L, "customer@example.com"))
                .isInstanceOf(IllegalStateException.class);

        verify(inventoryServiceClient, never()).restoreEventCapacity(anyLong(), anyLong());
        verify(orderRepository, never()).delete(any());
    }

    private BookingEvent bookingEvent() {
        return BookingEvent.builder()
                .userId(1L)
                .eventId(2L)
                .ticketCount(3L)
                .totalPrice(new BigDecimal("147.00"))
                .build();
    }
}
