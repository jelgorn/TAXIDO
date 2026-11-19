package eu.taxido.backend.dispatch.infrastructure;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;
import eu.taxido.backend.pricing.application.GoogleCallBudget;

/** Bounded per-JVM state. No-deadline bookings remain charged; exhaustion fails closed. AD03 owns distributed coordination. */
final class EtaProviderGuard {
    private final AutomaticDispatchSettings settings;
    private final GoogleCallBudget shared;
    private final Clock clock;
    private final Map<UUID,BookingBudget> bookings=new HashMap<>();
    private final ArrayDeque<Call> calls=new ArrayDeque<>();
    private final ArrayDeque<Failure> failures=new ArrayDeque<>();
    private long openedAt;
    private boolean open,probe;
    EtaProviderGuard(AutomaticDispatchSettings settings,GoogleCallBudget shared,Clock clock) {this.settings=settings;this.shared=shared;this.clock=clock;}
    enum Permit {NORMAL,PROBE,DENIED}
    synchronized Permit circuitPermit() {
        if(!open) return Permit.NORMAL;
        if(probe || System.nanoTime()-openedAt<settings.breakerOpen().toNanos()) return Permit.DENIED;
        probe=true;return Permit.PROBE;
    }
    synchronized void circuitResult(Permit permit,Boolean failed) {
        if(failed==null) {if(permit==Permit.PROBE) probe=false;return;}
        long now=System.nanoTime();
        if(permit==Permit.PROBE) {probe=false;if(failed) {openedAt=now;return;}open=false;failures.clear();}
        else if(open) return;
        while(!failures.isEmpty() && now-failures.getFirst().at()>=settings.breakerWindow().toNanos()) failures.removeFirst();
        if(failures.size()==100) failures.removeFirst();failures.addLast(new Failure(now,failed));
        if(failures.size()>=settings.breakerSamples() && failures.stream().filter(Failure::failed).count()*2>=failures.size()) {open=true;openedAt=now;}
    }
    synchronized boolean budget(DispatchPickup pickup,int elements,boolean round) {
        Instant now=clock.instant();long tick=System.nanoTime();
        bookings.entrySet().removeIf(e->e.getValue().deadline!=null && !now.isBefore(e.getValue().deadline));
        if(pickup.searchDeadline()!=null && !now.isBefore(pickup.searchDeadline())) return false;
        var booking=bookings.get(pickup.bookingId());
        if(booking==null && bookings.size()>=settings.trackedBookings()) return false;
        if(booking==null) {booking=new BookingBudget(pickup.searchDeadline());bookings.put(pickup.bookingId(),booking);}
        while(!calls.isEmpty() && tick-calls.getFirst().at()>=java.util.concurrent.TimeUnit.MINUTES.toNanos(1)) calls.removeFirst();
        if(elements<1 || elements>settings.candidates() || booking.elements+elements>settings.bookingElements()
                || (round && booking.rounds>=settings.maxRounds()) || calls.size()>=settings.callsPerMinute()
                || calls.stream().mapToInt(Call::elements).sum()+elements>settings.elementsPerMinute() || (shared!=null && !shared.acquire(false))) return false;
        booking.elements+=elements;if(round) booking.rounds++;calls.addLast(new Call(tick,elements));return true;
    }
    private static final class BookingBudget {
        final Instant deadline;int elements,rounds;
        BookingBudget(Instant deadline) {this.deadline=deadline;}
    }
    private record Call(long at,int elements) { }
    private record Failure(long at,boolean failed) { }
}
