package eu.taxido.backend.bookings.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record BookingListItem(UUID bookingId,UUID quoteId,String status,Instant createdAt,
                              String paymentMethod,String vehicleCategory,String currency,BigDecimal grossTotal) { }
