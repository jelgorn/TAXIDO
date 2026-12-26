package eu.taxido.backend.identity.application;

/** Where a password attempt comes from: the peer address and, if it has one, the known-device token. */
public record LoginSource(String address, String device) {

    public LoginSource {
        address = network(address);
        if (device != null && !device.matches("[A-Za-z0-9_-]{43}")) device = null;
    }

    public static LoginSource of(String address) {
        return new LoginSource(address, null);
    }

    /** One subscriber usually owns a whole IPv6 /64, so its single addresses are not separate sources. */
    static String network(String address) {
        if (address == null || address.indexOf(':') < 0) return address;
        try {
            byte[] bytes = java.net.InetAddress.getByName(address.replaceFirst("%.*", "")).getAddress();
            return bytes.length == 16 ? java.util.HexFormat.of().formatHex(bytes, 0, 8) + "::/64" : address;
        } catch (java.net.UnknownHostException notLiteral) {
            return address;
        }
    }

    @Override public String toString() { return "LoginSource[redacted]"; }
}
