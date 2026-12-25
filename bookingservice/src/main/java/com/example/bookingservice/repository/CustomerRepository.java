package com.example.bookingservice.repository;

import com.example.bookingservice.entity.Customer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface CustomerRepository  extends JpaRepository<Customer,Long> {
    Optional<Customer> findByEmail(String email);
}
