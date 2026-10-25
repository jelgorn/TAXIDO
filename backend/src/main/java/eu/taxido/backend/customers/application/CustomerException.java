package eu.taxido.backend.customers.application;

public class CustomerException extends RuntimeException {
    public CustomerException() {
        super("A customer profile has not been created.");
    }
}
