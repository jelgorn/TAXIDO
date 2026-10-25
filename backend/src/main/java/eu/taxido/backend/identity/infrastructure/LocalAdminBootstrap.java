package eu.taxido.backend.identity.infrastructure;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Offline local operator tool. No Spring context, HTTP server, new account or password. */
public final class LocalAdminBootstrap {
    private LocalAdminBootstrap() { }
    public static void main(String[] args) {
        try {
            bootstrap(System.getenv());
            System.out.println("Initial local ADMIN role granted to the existing verified account.");
        } catch (Exception failure) {
            System.err.println("Local ADMIN bootstrap refused or failed. Check the documented local prerequisites.");
            System.exit(1);
        }
    }

    public static UUID bootstrap(Map<String,String> environment) throws SQLException {
        String database=environment.getOrDefault("TAXIDO_DB_NAME","");
        String port=environment.getOrDefault("TAXIDO_DB_PORT","");
        String email=environment.getOrDefault("TAXIDO_LOCAL_ADMIN_EMAIL","").strip().toLowerCase(Locale.ROOT);
        String username=environment.getOrDefault("TAXIDO_ADMIN_PROVISIONING_USERNAME","");
        String password=environment.getOrDefault("TAXIDO_ADMIN_PROVISIONING_PASSWORD","");
        if (!"confirm-local-initial-admin".equals(environment.get("TAXIDO_LOCAL_ADMIN_BOOTSTRAP"))
                || !database.matches("[a-z][a-z0-9_]{0,56}_local") || !port.matches("[0-9]{1,5}")
                || Integer.parseInt(port)<1 || Integer.parseInt(port)>65535 || email.isEmpty() || email.length()>254
                || !username.matches("[a-z_][a-z0-9_]{0,62}") || username.equals("taxido_app") || username.equals("taxido_migration")
                || password.isEmpty() || !environment.getOrDefault("TAXIDO_DB_URL","").isBlank()) {
            throw new IllegalArgumentException("Explicit local bootstrap configuration is required.");
        }
        String url="jdbc:postgresql://127.0.0.1:"+port+"/"+database+"?loggerLevel=OFF";
        try (var connection=DriverManager.getConnection(url,username,password)) {
            connection.setAutoCommit(false);
            try {
                UUID account;
                try (var select=connection.prepareStatement("SELECT taxido.bootstrap_initial_admin(?)")) {
                    select.setString(1,email);
                    try (var row=select.executeQuery()) {
                        if (!row.next()) throw new IllegalStateException("A verified active account is required.");
                        account=row.getObject(1,UUID.class);
                    }
                }
                connection.commit(); return account;
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                if (failure instanceof SQLException sql && "55000".equals(sql.getSQLState())) {
                    throw new IllegalStateException("Local ADMIN bootstrap prerequisites are not satisfied.");
                }
                throw failure;
            }
        }
    }
}
