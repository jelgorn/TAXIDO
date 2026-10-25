package eu.taxido.backend.customers.api;

import eu.taxido.backend.customers.application.CustomerException;
import eu.taxido.backend.identity.application.IdentityException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = CustomerController.class)
class CustomerExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(CustomerExceptionHandler.class);

    @ExceptionHandler(CustomerException.class)
    ResponseEntity<Error> missingProfile() {
        return response(404, "CUSTOMER_NOT_FOUND", "A customer profile has not been created.");
    }

    @ExceptionHandler(IdentityException.class)
    ResponseEntity<Error> denied(IdentityException exception) {
        return response(exception.status().value(), exception.code(), exception.getMessage());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<Error> invalidRequest() {
        return response(400, "INVALID_REQUEST", "Request data is invalid.");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<Error> contentType() {
        return response(415, "UNSUPPORTED_MEDIA_TYPE", "Use application/json.");
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Error> unavailableStore() {
        log.error("Customer store unavailable");
        return response(503, "CUSTOMERS_UNAVAILABLE", "Customer service is unavailable.");
    }

    private ResponseEntity<Error> response(int status, String code, String message) {
        return ResponseEntity.status(status).header("Cache-Control", "no-store").body(new Error(status, code, message));
    }

    record Error(int status, String code, String message) { }
}
