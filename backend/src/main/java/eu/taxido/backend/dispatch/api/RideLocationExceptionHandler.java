package eu.taxido.backend.dispatch.api;

import eu.taxido.backend.dispatch.application.DispatchException;
import eu.taxido.backend.drivers.application.DriverException;
import eu.taxido.backend.identity.application.IdentityException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes=RideLocationController.class)
class RideLocationExceptionHandler {
    @ExceptionHandler(DispatchException.class) ResponseEntity<Error> dispatch(DispatchException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(DriverException.class) ResponseEntity<Error> driver(DriverException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(IdentityException.class) ResponseEntity<Error> identity(IdentityException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler({MethodArgumentNotValidException.class,HttpMessageNotReadableException.class,MethodArgumentTypeMismatchException.class})
    ResponseEntity<Error> invalid() {return error(400,"INVALID_REQUEST","Location request is invalid.");}
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class) ResponseEntity<Error> media() {return error(415,"UNSUPPORTED_MEDIA_TYPE","Use application/json.");}
    @ExceptionHandler(DataAccessException.class) ResponseEntity<Error> unavailable() {return error(503,"TRACKING_UNAVAILABLE","Ride tracking is temporarily unavailable.");}
    private ResponseEntity<Error> error(int status,String code,String message) {return ResponseEntity.status(status).header("Cache-Control","no-store").body(new Error(status,code,message));}
    record Error(int status,String code,String message) { }
}
