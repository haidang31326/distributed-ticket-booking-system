package com.example.orderservice.controller;

import com.example.orderservice.response.OrderResponse;
import com.example.orderservice.entity.Order;
import com.example.orderservice.repository.OrderRepository;
import com.example.orderservice.service.OrderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/orders")
public class OrderController {
    private final OrderService orderService;

    public OrderController(OrderService orderService) {

        this.orderService = orderService;
    }
    @GetMapping("/history")
    public ResponseEntity<List<OrderResponse>> getOrderHistory(@RequestParam("CustomerID") Long CustomerID) {
        List<OrderResponse> listOrder = orderService.getAllOrder(CustomerID);
        return ResponseEntity.ok(listOrder);
    }

    @DeleteMapping("/{orderId}/cancel")
    public ResponseEntity<Void> cancelOrder(@PathVariable("orderId") Long orderId) {
        orderService.cancelOrder(orderId);
        return ResponseEntity.ok().build();
    }
}
