package eu.taxido.backend.bookings.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.annotation.JsonInclude;

public record BookingView(UUID bookingId,UUID customerId,UUID quoteId,String status,String paymentMethod,Instant createdAt,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Instant arrivedAt,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Instant startedAt,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Instant completedAt,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Instant abortedAt,
                          Contact contact,Price price,List<Stop> stops,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Driver driver,
                          @JsonInclude(JsonInclude.Include.NON_NULL) BookingRideData.Vehicle vehicle,
                          @JsonInclude(JsonInclude.Include.NON_NULL) eu.taxido.backend.payments.application.PaymentView payment,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Integer rating,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Boolean abortedByDriver) {
    public BookingView {stops=List.copyOf(stops);}
    public BookingView(UUID bookingId,UUID customerId,UUID quoteId,String status,String paymentMethod,Instant createdAt,Instant arrivedAt,Instant startedAt,Instant completedAt,Instant abortedAt,Contact contact,Price price,List<Stop> stops){
        this(bookingId,customerId,quoteId,status,paymentMethod,createdAt,arrivedAt,startedAt,completedAt,abortedAt,contact,price,stops,null,null,null,null,null);
    }
    public record Driver(UUID driverId,String displayName,String profileImageReference,BigDecimal ratingAverage,long ratingCount){
        @Override public String toString(){return "Driver[redacted]";}
    }
    public record Contact(String name,String phoneNumber) {@Override public String toString() {return "Contact[redacted]";}}
    public record Price(UUID tariffVersionId,String vehicleCategory,String currency,BigDecimal netTotal,BigDecimal vatTotal,BigDecimal grossTotal) { }
    public record Stop(int position,String kind,BigDecimal latitude,BigDecimal longitude,String name,String formattedAddress,String placeId,String source,String verification,
                       @JsonInclude(JsonInclude.Include.NON_NULL) Instant routeExpiresAt) {
        public Stop(int position,String kind,BigDecimal latitude,BigDecimal longitude,String name,String formattedAddress,String placeId,String source,String verification){
            this(position,kind,latitude,longitude,name,formattedAddress,placeId,source,verification,null);
        }
        public Stop(int position,String kind,BigDecimal latitude,BigDecimal longitude){this(position,kind,latitude,longitude,null,null,null,"UNKNOWN","UNVERIFIED");}
        @Override public String toString() {return "Stop[position="+position+"]";}}
    @Override public String toString() {return "BookingView[bookingId="+bookingId+"]";}
}
