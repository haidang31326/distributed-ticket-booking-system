package com.dang.microservices.service;

import org.springframework.orm.ObjectOptimisticLockingFailureException;
import com.dang.microservices.repository.EventRepository;
import com.dang.microservices.repository.VenueRepository;
import com.dang.microservices.entity.Event;
import com.dang.microservices.entity.Venue;
import com.dang.microservices.exception.EventNotFoundException;
import com.dang.microservices.exception.VenueNotFoundException;
import com.dang.microservices.response.EventInventoryResponse;
import com.dang.microservices.response.VenueInventoryResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.stream.Collectors;
@Slf4j
@Service
public class InventoryService {
    private final VenueRepository venueRepository;
    private final EventRepository eventRepository;
    private final TransactionTemplate transactionTemplate;
    private final static int MAX_RETRIES = 3;

    public InventoryService( VenueRepository venueRepository,  EventRepository eventRepository,TransactionTemplate transactionTemplate) {
        this.venueRepository = venueRepository;
        this.eventRepository = eventRepository;
        this.transactionTemplate = transactionTemplate;
    }

    public List<EventInventoryResponse> getAllEvents() {
        final List<Event> events = eventRepository.findAll();

        return events.stream().map(event -> EventInventoryResponse.builder()
                .event(event.getName())
                .capacity(event.getLeftCapacity())
                .leftCapacity(event.getLeftCapacity())
                .totalCapacity(event.getTotalCapacity())
                .venue(event.getVenue())
                .ticketPrice(event.getPrice())
                .eventId(event.getId())
                .build()).collect(Collectors.toList());
    }

    public VenueInventoryResponse getVenueById(Long venueId) {
        final Venue venue = venueRepository.findById(venueId).orElseThrow(() -> new VenueNotFoundException("Venue with id " + venueId + " not found"));

        return VenueInventoryResponse.builder()
                .venueId(venue.getId())
                .venueName(venue.getName())
                .totalCapacity(venue.getTotalCapacity())
                .build();
    }
    public EventInventoryResponse getEventInventory(Long eventId) {

        final Event event = eventRepository.findById(eventId).orElseThrow(() ->  new EventNotFoundException("Event with id " + eventId + " not found"));
        return EventInventoryResponse.builder()
                .event(event.getName())
                .capacity(event.getLeftCapacity())
                .leftCapacity(event.getLeftCapacity())
                .totalCapacity(event.getTotalCapacity())
                .venue(event.getVenue())
                .eventId(event.getId())
                .ticketPrice(event.getPrice())
                .build();
    }

    public void updateEventCapacity(Long eventId, Long ticketsBooked) {
       for(int attempt = 1; attempt <= MAX_RETRIES;attempt++) {
           try {
                transactionTemplate.executeWithoutResult(status -> {
                    final Event event = eventRepository.findById(eventId).orElseThrow(() -> new EventNotFoundException("Event with id " + eventId + " not found"));
                    if (ticketsBooked > event.getLeftCapacity()) {
                        throw new IllegalArgumentException("Not enough tickets available for event " + eventId);
                    }
                    event.setLeftCapacity(event.getLeftCapacity() - ticketsBooked);
                    eventRepository.saveAndFlush(event);
                    log.info("Updated event capacity for eventId {}: new capacity is {}", eventId, event.getLeftCapacity());
                });
                return;
           }catch (RuntimeException e) {
                log.warn("Cannot update capacity ");
                if(attempt==MAX_RETRIES) {
                    throw e;
                }
           }
       }
    }
    @Transactional
    public VenueInventoryResponse createVenue(Venue venue) {
        final Venue savedVenue = venueRepository.save(venue);
        return VenueInventoryResponse.builder()
                .venueId(savedVenue.getId())
                .venueName(savedVenue.getName())
                .totalCapacity(savedVenue.getTotalCapacity())
                .build();

    }
    @Transactional
    public EventInventoryResponse createEvent(Event event, Long venueId ) {
        Venue venue = venueRepository.findById(venueId)
            .orElseThrow(() -> new VenueNotFoundException("Venue with id " + venueId + " not found"));
        validateCapacity(event.getTotalCapacity(), event.getLeftCapacity());
        event.setVenue(venue);
        final Event savedEvent = eventRepository.save(event);
        return EventInventoryResponse.builder()
                .eventId(savedEvent.getId())
                .event(savedEvent.getName())
                .capacity(savedEvent.getLeftCapacity())
                .leftCapacity(savedEvent.getLeftCapacity())
                .totalCapacity(savedEvent.getTotalCapacity())
                .venue(savedEvent.getVenue())
                .ticketPrice(savedEvent.getPrice())
                .build();
    }
    @Transactional
    public EventInventoryResponse updateEvent(Long eventId, Event updatedEvent) {
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new EventNotFoundException("Event with id " + eventId + " not found"));
        if(updatedEvent.getName() != null) event.setName(updatedEvent.getName());
        if(updatedEvent.getPrice() != null) event.setPrice(updatedEvent.getPrice());
        if(updatedEvent.getTotalCapacity() != null) event.setTotalCapacity(updatedEvent.getTotalCapacity());
        if(updatedEvent.getLeftCapacity() != null) event.setLeftCapacity(updatedEvent.getLeftCapacity());
        validateCapacity(event.getTotalCapacity(), event.getLeftCapacity());
        Event savedEvent = eventRepository.save(event);
        return EventInventoryResponse.builder()
                .eventId(savedEvent.getId())
                .event(savedEvent.getName())
                .capacity(savedEvent.getLeftCapacity())
                .leftCapacity(savedEvent.getLeftCapacity())
                .totalCapacity(savedEvent.getTotalCapacity())
                .venue(savedEvent.getVenue())
                .ticketPrice(savedEvent.getPrice())
                .build();
    }
    @Transactional
    public void deleteEvent(Long eventId) {
        if (!eventRepository.existsById(eventId)) {
            throw new EventNotFoundException("Event with id " + eventId + " not found");
        }
        eventRepository.deleteById(eventId);
    }

    @Transactional
    public void restoreEventCapacity(Long eventId, Long ticketsCancelled) {
        Event event = eventRepository.findById(eventId).orElseThrow(() -> new EventNotFoundException("Event with id " + eventId + " not found"));
        if (event.getLeftCapacity() + ticketsCancelled > event.getTotalCapacity()) {
            throw new IllegalArgumentException("Restored capacity cannot exceed total capacity for event " + eventId);
        }
        event.setLeftCapacity(event.getLeftCapacity() + ticketsCancelled);
        eventRepository.saveAndFlush(event);
        log.info("Restored event capacity for eventId {}: new capacity is {}", eventId, event.getLeftCapacity());
    }

    private void validateCapacity(Long totalCapacity, Long leftCapacity) {
        if (leftCapacity > totalCapacity) {
            throw new IllegalArgumentException("leftCapacity cannot exceed totalCapacity");
        }
    }
}
