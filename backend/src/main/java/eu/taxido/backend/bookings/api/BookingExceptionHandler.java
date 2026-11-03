package eu.taxido.backend.bookings.api;

import eu.taxido.backend.bookings.application.BookingException;
import eu.taxido.backend.customers.application.CustomerException;
import eu.taxido.backend.pricing.application.PricingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes=BookingController.class)
class BookingExceptionHandler {
    private static final Logger log=LoggerFactory.getLogger(BookingExceptionHandler.class);
    @ExceptionHandler(BookingException.class)
    ResponseEntity<Error> booking(BookingException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(eu.taxido.backend.payments.application.PaymentException.class)
    ResponseEntity<Error> payment(eu.taxido.backend.payments.application.PaymentException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(PricingException.class)
    ResponseEntity<Error> pricing(PricingException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(CustomerException.class)
    ResponseEntity<Error> profile() {return error(404,"CUSTOMER_NOT_FOUND","A customer profile has not been created.");}
    @ExceptionHandler({MethodArgumentNotValidException.class,HttpMessageNotReadableException.class,MethodArgumentTypeMismatchException.class})
    ResponseEntity<Error> invalid() {return error(400,"INVALID_REQUEST","Booking request is invalid.");}
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<Error> media() {return error(415,"UNSUPPORTED_MEDIA_TYPE","Use application/json.");}
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Error> conflict() {return error(409,"BOOKING_CONFLICT","Booking creation conflicts with existing data.");}
    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Error> unavailable() {log.error("Booking data store unavailable");return error(503,"BOOKINGS_UNAVAILABLE","Booking service is unavailable.");}
    private ResponseEntity<Error> error(int status,String code,String message) {return ResponseEntity.status(status).header("Cache-Control","no-store").body(new Error(status,code,message));}
    record Error(int status,String code,String message) { }
}
