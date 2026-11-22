package eu.taxido.backend.payments.api;

import eu.taxido.backend.payments.application.PaymentException;
import eu.taxido.backend.bookings.application.BookingException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.core.Ordered;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes={PaymentController.class,PaymentIntentController.class,PaymentIntentRetentionController.class,GoPayNotificationController.class})
public class PaymentExceptionHandler {
    @ExceptionHandler(PaymentException.class) ResponseEntity<Error> payment(PaymentException e) {return error(e.status().value(),e.code());}
    @ExceptionHandler(eu.taxido.backend.pricing.application.PricingException.class) ResponseEntity<Error> pricing(eu.taxido.backend.pricing.application.PricingException e) {return error(e.status().value(),e.code());}
    @ExceptionHandler(eu.taxido.backend.customers.application.CustomerException.class) ResponseEntity<Error> profile() {return error(404,"CUSTOMER_NOT_FOUND");}
    @ExceptionHandler(BookingException.class) ResponseEntity<Error> booking(BookingException e) {return error(e.status().value(),e.code());}
    @ExceptionHandler(eu.taxido.backend.identity.application.IdentityException.class) ResponseEntity<Error> identity(eu.taxido.backend.identity.application.IdentityException e) {return error(e.status().value(),e.code());}
    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<Error> invalid() {return error(400,"INVALID_REQUEST");}
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class) ResponseEntity<Error> conflict() {return error(409,"PAYMENT_CONFLICT");}
    @ExceptionHandler(org.springframework.dao.DataAccessException.class) ResponseEntity<Error> unavailable() {return error(503,"PAYMENT_UNAVAILABLE");}
    private ResponseEntity<Error> error(int status,String code) {return ResponseEntity.status(status).header("Cache-Control","no-store").body(new Error(status,code));}
    record Error(int status,String code) { }
}
