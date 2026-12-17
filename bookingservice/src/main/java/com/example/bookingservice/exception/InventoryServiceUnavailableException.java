package com.example.bookingservice.exception;

public class InventoryServiceUnavailableException extends RuntimeException{
    public InventoryServiceUnavailableException(String mess,Throwable err) {
        super(mess,err);
    }
}
