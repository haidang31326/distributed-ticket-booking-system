package com.example.orderservice.exception;

public class OrderNotFoundException extends RuntimeException{
    public OrderNotFoundException(String mess , Throwable err) {
        super(mess,err);
    }
    public OrderNotFoundException() {

    }
}
