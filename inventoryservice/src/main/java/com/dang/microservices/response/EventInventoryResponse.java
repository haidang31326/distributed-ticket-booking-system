package com.dang.microservices.response;

import com.dang.microservices.entity.Venue;
import lombok.*;

import java.math.BigDecimal;

@Data
@Builder
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class EventInventoryResponse {
    private Long eventId;
    private String event;
    private Long capacity;
    private Long leftCapacity;
    private Long totalCapacity;
    private Venue venue;
    private BigDecimal ticketPrice;

}
