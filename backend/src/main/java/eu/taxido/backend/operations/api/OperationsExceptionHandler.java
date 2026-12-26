package eu.taxido.backend.operations.api;

import eu.taxido.backend.bookings.application.BookingException;
import eu.taxido.backend.operations.application.OperationsException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes={OperationsController.class,CustomerReportController.class})
class OperationsExceptionHandler {
    @ExceptionHandler(OperationsException.class) ResponseEntity<Error> operations(OperationsException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(BookingException.class) ResponseEntity<Error> booking(BookingException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(eu.taxido.backend.customers.application.CustomerException.class) ResponseEntity<Error> profile() {return error(404,"CUSTOMER_NOT_FOUND","A customer profile has not been created.");}
    @ExceptionHandler({MethodArgumentNotValidException.class,HttpMessageNotReadableException.class,MethodArgumentTypeMismatchException.class})
    ResponseEntity<Error> invalid() {return error(400,"INVALID_REQUEST","Request is invalid.");}
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class) ResponseEntity<Error> media() {return error(415,"UNSUPPORTED_MEDIA_TYPE","Use application/json.");}
    @ExceptionHandler(DataAccessException.class) ResponseEntity<Error> unavailable() {return error(503,"OPERATIONS_UNAVAILABLE","Operations service is unavailable.");}
    private ResponseEntity<Error> error(int status,String code,String message) {return ResponseEntity.status(status).header("Cache-Control","no-store").body(new Error(status,code,message));}
    record Error(int status,String code,String message) { }
}
