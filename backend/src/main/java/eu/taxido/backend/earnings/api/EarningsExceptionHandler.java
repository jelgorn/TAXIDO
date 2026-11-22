package eu.taxido.backend.earnings.api;

import eu.taxido.backend.earnings.application.EarningsException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes=DriverEarningsController.class)
class EarningsExceptionHandler {
    @ExceptionHandler(EarningsException.class) ResponseEntity<Error> earnings(EarningsException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(MethodArgumentTypeMismatchException.class) ResponseEntity<Error> invalid() {return error(400,"INVALID_REQUEST","Earnings pagination is invalid.");}
    @ExceptionHandler(DataAccessException.class) ResponseEntity<Error> unavailable() {return error(503,"EARNINGS_UNAVAILABLE","Earnings service is unavailable.");}
    private ResponseEntity<Error> error(int status,String code,String message) {return ResponseEntity.status(status).header("Cache-Control","no-store").body(new Error(status,code,message));}
    record Error(int status,String code,String message) { }
}
