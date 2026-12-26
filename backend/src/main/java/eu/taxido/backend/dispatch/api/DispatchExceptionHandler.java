package eu.taxido.backend.dispatch.api;
import java.sql.SQLException;
import eu.taxido.backend.dispatch.application.DispatchException;
import eu.taxido.backend.bookings.application.BookingException;
import eu.taxido.backend.drivers.application.DriverException;
import eu.taxido.backend.vehicles.application.VehicleException;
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
@RestControllerAdvice(assignableTypes={DriverOfferController.class,DriverBookingController.class,DriverDemoMapController.class,BookingFulfillmentController.class,AdminRideController.class,CustomerRideController.class})
class DispatchExceptionHandler {
    @ExceptionHandler(DispatchException.class) ResponseEntity<Error> dispatch(DispatchException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(eu.taxido.backend.payments.application.PaymentException.class) ResponseEntity<Error> payment(eu.taxido.backend.payments.application.PaymentException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(BookingException.class) ResponseEntity<Error> booking(BookingException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(eu.taxido.backend.customers.application.CustomerException.class) ResponseEntity<Error> profile() {return error(404,"CUSTOMER_NOT_FOUND","A customer profile has not been created.");}
    @ExceptionHandler({DriverException.class,VehicleException.class}) ResponseEntity<Error> ineligible() {return error(409,"CANDIDATE_NOT_ELIGIBLE","Driver and vehicle are not eligible for this operation.");}
    @ExceptionHandler({MethodArgumentNotValidException.class,HttpMessageNotReadableException.class,MethodArgumentTypeMismatchException.class}) ResponseEntity<Error> invalid() {return error(400,"INVALID_REQUEST","Dispatch request is invalid.");}
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class) ResponseEntity<Error> media() {return error(415,"UNSUPPORTED_MEDIA_TYPE","Use application/json.");}
    @ExceptionHandler(DataIntegrityViolationException.class) ResponseEntity<Error> conflict(DataIntegrityViolationException failure) {
        if(failure.getMostSpecificCause() instanceof SQLException sql && "23514".equals(sql.getSQLState())
                && sql.getMessage().lines().findFirst().orElse("").endsWith(": Automatic offer expired before response commit"))
            return error(409,"OFFER_NOT_ACTIONABLE","Offer has expired.");
        return error(409,"OFFER_STATE_CONFLICT","Offer operation conflicts with stored data.");
    }
    @ExceptionHandler(DataAccessException.class) ResponseEntity<Error> unavailable() {return error(503,"DISPATCH_UNAVAILABLE","Dispatch service is unavailable.");}
    private ResponseEntity<Error> error(int status,String code,String message) {return ResponseEntity.status(status).header("Cache-Control","no-store").body(new Error(status,code,message));}
    record Error(int status,String code,String message) { }
}
