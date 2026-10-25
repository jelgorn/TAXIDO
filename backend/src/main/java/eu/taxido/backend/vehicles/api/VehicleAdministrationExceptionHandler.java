package eu.taxido.backend.vehicles.api;

import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.vehicles.application.VehicleException;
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
@RestControllerAdvice(assignableTypes=VehicleAdministrationController.class)
class VehicleAdministrationExceptionHandler {
    private static final Logger log=LoggerFactory.getLogger(VehicleAdministrationExceptionHandler.class);
    @ExceptionHandler(VehicleException.class)
    ResponseEntity<Error> domain(VehicleException e) { return error(e.status().value(),e.code(),e.getMessage()); }
    @ExceptionHandler(IdentityException.class)
    ResponseEntity<Error> denied(IdentityException e) { return error(e.status().value(),e.code(),e.getMessage()); }
    @ExceptionHandler({HttpMessageNotReadableException.class,MethodArgumentNotValidException.class,MethodArgumentTypeMismatchException.class,IllegalArgumentException.class})
    ResponseEntity<Error> invalid() { return error(400,"INVALID_REQUEST","Request data is invalid."); }
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<Error> contentType() { return error(415,"UNSUPPORTED_MEDIA_TYPE","Use application/json."); }
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Error> conflict() { return error(409,"ADMINISTRATION_CONFLICT","The requested change conflicts with existing data."); }
    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Error> unavailable() { log.error("Vehicle administration store unavailable"); return error(503,"VEHICLES_UNAVAILABLE","Vehicle service is unavailable."); }
    private ResponseEntity<Error> error(int status,String code,String message) {
        return ResponseEntity.status(status).header("Cache-Control","no-store").body(new Error(status,code,message));
    }
    record Error(int status,String code,String message) { }
}
