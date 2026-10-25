package eu.taxido.backend.identity.api;

public record ApiError(int status, String code, String message) {
}
