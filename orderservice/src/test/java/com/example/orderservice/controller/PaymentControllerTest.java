package com.example.orderservice.controller;

import com.example.orderservice.entity.Order;
import com.example.orderservice.service.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PaymentControllerTest {
    private OrderService orderService;
    private PaymentController paymentController;

    @BeforeEach
    void setUp() {
        orderService = mock(OrderService.class);
        paymentController = new PaymentController(orderService, "sk_test_dummy");
        ReflectionTestUtils.setField(paymentController, "webhookSecret", "whsec_dummy");
    }

    @Test
    void createCheckoutSession_throwsWhenOrderAlreadyPaid() {
        Order paidOrder = Order.builder()
                .id(1L)
                .status("PAID")
                .build();
        when(orderService.getOrderByIdForUser(1L, "customer@example.com")).thenReturn(paidOrder);

        assertThatThrownBy(() -> paymentController.createCheckoutSession(1L, "customer@example.com"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already paid");
    }

    @Test
    void createCheckoutSession_throwsWhenOrderExpired() {
        Order expiredOrder = Order.builder()
                .id(2L)
                .status("EXPIRED")
                .build();
        when(orderService.getOrderByIdForUser(2L, "customer@example.com")).thenReturn(expiredOrder);

        assertThatThrownBy(() -> paymentController.createCheckoutSession(2L, "customer@example.com"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void handleStripeWebhook_returnsBadRequestWhenSignatureInvalid() {
        ResponseEntity<String> response = paymentController.handleStripeWebhook("{}", "invalid_sig");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
