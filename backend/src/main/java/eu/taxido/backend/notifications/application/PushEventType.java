package eu.taxido.backend.notifications.application;

import java.time.Duration;

public enum PushEventType {
    OFFER_AVAILABLE(false,0,true),
    OFFER_UNAVAILABLE(false,120,false),
    DRIVER_RIDE_COMPLETED(false,300,false),
    DRIVER_RIDE_ABORTED(false,300,false),
    ASSIGNED(true,600,true),
    ARRIVED(true,600,true),
    IN_PROGRESS(true,600,true),
    COMPLETED(true,3600,true),
    CANCELLED(true,3600,true),
    ABORTED(true,3600,true),
    EXPIRED(true,3600,true),
    CAPTURED(true,3600,true),
    VOIDED(true,3600,true);

    private final boolean customer;
    private final Duration ttl;
    private final boolean visible;
    PushEventType(boolean customer,long seconds,boolean visible) {
        this.customer=customer;this.ttl=Duration.ofSeconds(seconds);this.visible=visible;
    }
    public boolean customer() {return customer;}
    public Duration ttl() {return ttl;}
    public boolean visible() {return visible;}
}
