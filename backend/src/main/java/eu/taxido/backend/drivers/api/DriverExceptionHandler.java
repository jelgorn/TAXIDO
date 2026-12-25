package eu.taxido.backend.drivers.api;

import eu.taxido.backend.drivers.application.DriverException;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.vehicles.application.VehicleException;
import eu.taxido.backend.fleet.application.FleetException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.HttpMediaTypeNotSupportedException;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes={DriverController.class,DriverAdministrationController.class,DriverCustomerProfileController.class,DriverLocationController.class,DriverRegistrationController.class})
class DriverExceptionHandler {
    private static final Logger log=LoggerFactory.getLogger(DriverExceptionHandler.class);
    @ExceptionHandler(DriverException.class)
    ResponseEntity<Error> driver(DriverException e) { return response(e.status().value(), e.code(), e.getMessage()); }
    @ExceptionHandler(IdentityException.class)
    ResponseEntity<Error> identity(IdentityException e) { return response(e.status().value(), e.code(), e.getMessage()); }
    @ExceptionHandler(VehicleException.class)
    ResponseEntity<Error> vehicle(VehicleException e) { return response(e.status().value(), e.code(), e.getMessage()); }
    @ExceptionHandler(FleetException.class)
    ResponseEntity<Error> fleet(FleetException e) { return response(e.status().value(),e.code(),e.getMessage()); }
    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Error> unavailable() {
        log.error("Driver data store unavailable");
        return response(503, "DRIVERS_UNAVAILABLE", "Driver service is unavailable.");
    }
    @ExceptionHandler({HttpMessageNotReadableException.class,MethodArgumentNotValidException.class,MethodArgumentTypeMismatchException.class})
    ResponseEntity<Error> invalid() { return response(400,"INVALID_REQUEST","Request data is invalid."); }
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<Error> contentType() { return response(415,"UNSUPPORTED_MEDIA_TYPE","Use application/json."); }
    @ExceptionHandler({DataIntegrityViolationException.class,PessimisticLockingFailureException.class})
    ResponseEntity<Error> conflict() { return response(409,"ADMINISTRATION_CONFLICT","The requested change conflicts with existing data."); }
    private ResponseEntity<Error> response(int status, String code, String message) {
        return ResponseEntity.status(status).header("Cache-Control", "no-store").body(new Error(status, code, message));
    }
    record Error(int status, String code, String message) { }
}
