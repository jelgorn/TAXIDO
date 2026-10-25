package eu.taxido.backend.bookings.application;

import org.springframework.http.HttpStatus;

public class BookingException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    public BookingException(HttpStatus status,String code,String message) {super(message);this.status=status;this.code=code;}
    public HttpStatus status() {return status;}
    public String code() {return code;}
}
