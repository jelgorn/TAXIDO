package eu.taxido.backend.notifications.application;

import java.time.Duration;
import java.util.Map;

public interface PushProvider {
    enum Outcome { ACCEPTED,UNREGISTERED,CREDENTIAL_FAILURE,INVALID_PAYLOAD,QUOTA,UNAVAILABLE,UNKNOWN }
    record Result(Outcome outcome,Duration retryAfter) { }
    Result send(String token,Map<String,String> data,Duration ttl);
}
