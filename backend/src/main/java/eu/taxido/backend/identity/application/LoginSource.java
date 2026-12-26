package eu.taxido.backend.identity.application;

/** Where a password attempt comes from: the peer address and, if it has one, the known-device token. */
public record LoginSource(String address, String device) {

    public LoginSource {
        if (device != null && !device.matches("[A-Za-z0-9_-]{43}")) device = null;
    }

    public static LoginSource of(String address) {
        return new LoginSource(address, null);
    }

    @Override public String toString() { return "LoginSource[redacted]"; }
}
