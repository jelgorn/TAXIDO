package eu.taxido.backend.pricing.api;

import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.pricing.application.PricingException;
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
@RestControllerAdvice(assignableTypes=TariffAdministrationController.class)
class TariffAdministrationExceptionHandler {
    @ExceptionHandler(PricingException.class)
    ResponseEntity<Error> pricing(PricingException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler(IdentityException.class)
    ResponseEntity<Error> identity(IdentityException e) {return error(e.status().value(),e.code(),e.getMessage());}
    @ExceptionHandler({HttpMessageNotReadableException.class,MethodArgumentNotValidException.class,MethodArgumentTypeMismatchException.class})
    ResponseEntity<Error> invalid() {return error(400,"INVALID_REQUEST","Tariff request is invalid.");}
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Error> conflict() {return error(409,"TARIFF_CONFLICT","Tariff scope or version conflicts with existing data.");}
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<Error> media() {return error(415,"UNSUPPORTED_MEDIA_TYPE","Use application/json.");}
    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Error> unavailable() {return error(503,"PRICING_UNAVAILABLE","Pricing service is unavailable.");}
    private ResponseEntity<Error> error(int status,String code,String message) {return ResponseEntity.status(status).header("Cache-Control","no-store").body(new Error(status,code,message));}
    record Error(int status,String code,String message) { }
}
