package eu.taxido.backend.notifications.api;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes=DeviceController.class)
class DeviceExceptionHandler {
    @ExceptionHandler({org.springframework.dao.DataIntegrityViolationException.class,org.springframework.dao.PessimisticLockingFailureException.class})
    ResponseEntity<Error> conflict() {return ResponseEntity.status(409).header("Cache-Control","no-store").body(new Error(409,"DEVICE_CONFLICT","Device registration conflicts with existing data."));}
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    ResponseEntity<Error> invalid() {return ResponseEntity.badRequest().header("Cache-Control","no-store").body(new Error(400,"INVALID_REQUEST","Request data is invalid."));}
    record Error(int status,String code,String message) { }
}
