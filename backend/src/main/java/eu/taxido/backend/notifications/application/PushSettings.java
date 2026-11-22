package eu.taxido.backend.notifications.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("taxido.notifications.push")
public record PushSettings(@DefaultValue("false") boolean enabled,@DefaultValue("false") boolean registrationEnabled,
        @DefaultValue("") String projectId,@DefaultValue("") String encryptionKey,
        @DefaultValue("eu.taxido.mobile.debug") String applicationId,@DefaultValue("test") String environment,
        @DefaultValue("5") int maxDevices,@DefaultValue("10") int batchSize,@DefaultValue("5") int maxAttempts,
        @DefaultValue("PT15S") Duration lease,@DefaultValue("PT10S") Duration timeout,@DefaultValue("PT0.2S") Duration sendInterval) {
    public PushSettings {
        if(maxDevices<1 || maxDevices>10 || batchSize<1 || batchSize>100 || maxAttempts<1 || maxAttempts>10
                || timeout.toMillis()<1000 || timeout.toMillis()>20000 || lease.toMillis()<timeout.toMillis()+5000 || lease.toMillis()>120000
                || sendInterval.toMillis()<100 || sendInterval.toMillis()>60000
                || !java.util.Set.of("eu.taxido.mobile","eu.taxido.mobile.debug").contains(applicationId)
                || !java.util.Set.of("test","staging","production").contains(environment)
                || environment.equals("production") && applicationId.endsWith(".debug")) throw new IllegalArgumentException("Invalid push limits");
        if((enabled || registrationEnabled) && (encryptionKey.isBlank() || !projectId.matches("[a-z][a-z0-9-]{4,62}")))
            throw new IllegalArgumentException("Push requires managed encryption key and Firebase project");
    }
    @Override public String toString() {return "PushSettings[redacted]";}
}
