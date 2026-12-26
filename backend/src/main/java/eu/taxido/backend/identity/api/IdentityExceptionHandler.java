package eu.taxido.backend.identity.api;

import eu.taxido.backend.identity.application.IdentityException;
import org.springframework.dao.DataAccessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
class IdentityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(IdentityExceptionHandler.class);

    @ExceptionHandler(IdentityException.class)
    ResponseEntity<ApiError> identityFailure(IdentityException exception) {
        var response = ResponseEntity.status(exception.status()).header("Cache-Control", "no-store");
        if (exception.status().value() == 429) {
            var wait = exception.retryAfter();
            response.header("Retry-After", wait == null ? "3600" : Long.toString(wait.toSeconds() + 1));
        }
        return response.body(new ApiError(exception.status().value(), exception.code(), exception.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ApiError> invalidRequest(Exception exception) {
        return response(400, "INVALID_REQUEST", "Request data is invalid.");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiError> invalidContentType() {
        return response(415, "UNSUPPORTED_MEDIA_TYPE", "Use application/json.");
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ApiError> missingResource() {
        return response(404, "NOT_FOUND", "Resource not found.");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpectedFailure(Exception exception) {
        log.error("Request failed ({})", exception.getClass().getSimpleName());
        return response(500, "INTERNAL_ERROR", "Request could not be completed.");
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiError> unavailableStore() {
        log.error("Identity store unavailable");
        return response(503, "IDENTITY_UNAVAILABLE", "Identity service is unavailable.");
    }

    private ResponseEntity<ApiError> response(int status, String code, String message) {
        return ResponseEntity.status(status).header("Cache-Control", "no-store")
                .body(new ApiError(status, code, message));
    }
}
