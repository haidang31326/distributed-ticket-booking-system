package com.example.orderservice.exception;

public class UserNotFoundException extends RuntimeException {
    public UserNotFoundException() {
        super("Customer not found");
    }

    public UserNotFoundException(String message) {
        super(message);
    }
}
