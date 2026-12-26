package eu.taxido.backend.dispatch.infrastructure;

import java.util.ArrayDeque;
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;

/** Per-JVM circuit breaker for the Matrix provider. */
final class EtaProviderGuard {
    private final AutomaticDispatchSettings settings;
    private final ArrayDeque<Failure> failures=new ArrayDeque<>();
    private long openedAt;
    private boolean open,probe;
    EtaProviderGuard(AutomaticDispatchSettings settings) {this.settings=settings;}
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
    private record Failure(long at,boolean failed) { }
}
