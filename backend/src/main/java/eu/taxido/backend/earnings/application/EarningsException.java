package eu.taxido.backend.earnings.application;

import org.springframework.http.HttpStatus;

public class EarningsException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    public EarningsException(HttpStatus status,String code,String message) {super(message);this.status=status;this.code=code;}
    public HttpStatus status() {return status;}
    public String code() {return code;}
}
