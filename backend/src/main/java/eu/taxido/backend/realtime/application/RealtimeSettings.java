package eu.taxido.backend.realtime.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("taxido.realtime.delivery")
public record RealtimeSettings(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("640") int connections,
        @DefaultValue("4") int perAccount,
        @DefaultValue("2") int perSession,
        @DefaultValue("1500") int reconnectMillis,
        @DefaultValue("4") int workers,
        @DefaultValue("640") int executorQueue,
        @DefaultValue("16") int replayBatch,
        @DefaultValue("250") int recoveryMillis,
        @DefaultValue("2000") int sessionCheckMillis,
        @DefaultValue("15000") int heartbeatMillis,
        @DefaultValue("5000") int writeTimeoutMillis,
        @DefaultValue("1800000") int streamTimeoutMillis,
        @DefaultValue("2000") int trackingMillis,
        @DefaultValue("2") int snapshotConcurrency,
        @DefaultValue("100") int snapshotLimit) {

    public RealtimeSettings {
        if (connections<1 || connections>5000 || perAccount<1 || perAccount>connections || perSession<1
                || perSession>perAccount || reconnectMillis<100 || workers<1 || workers>64
                || executorQueue<1 || executorQueue>10000 || replayBatch<1 || replayBatch>100
                || recoveryMillis<50 || sessionCheckMillis<recoveryMillis || heartbeatMillis<1000
                || writeTimeoutMillis<100 || streamTimeoutMillis<=heartbeatMillis || trackingMillis<1000
                || snapshotConcurrency<1 || snapshotConcurrency>16 || snapshotLimit<1 || snapshotLimit>500) {
            throw new IllegalArgumentException("Invalid realtime delivery bounds");
        }
    }
}
