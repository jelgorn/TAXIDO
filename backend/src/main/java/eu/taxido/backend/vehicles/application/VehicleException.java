package eu.taxido.backend.vehicles.application;

import org.springframework.http.HttpStatus;

public class VehicleException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    public VehicleException(HttpStatus status, String code, String message) {
        super(message); this.status=status; this.code=code;
    }
    public HttpStatus status() { return status; }
    public String code() { return code; }
}
