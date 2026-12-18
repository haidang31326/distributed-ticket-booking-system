package com.dang.microservices.exception;

public class ObjectOptimisticLockingFailureException extends RuntimeException {
    public ObjectOptimisticLockingFailureException(String mess,Throwable err) {
        super(mess,err);
    }
}
