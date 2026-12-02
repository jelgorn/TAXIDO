package eu.taxido.backend;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OfferRecoveryContractTest {
    @Test void delayedGetCannotOverlapOrReactivateAnExpiredOffer() {
        var recovery=new Recovery();
        recovery.observe("OFFERED",true,15_000,0,0);
        assertThat(recovery.canRespond(4_999)).isTrue();
        assertThat(recovery.begin(4_999)).isNull();
        var slow=recovery.begin(5_000);
        assertThat(slow.deadline()).isEqualTo(10_000);
        assertThat(recovery.canRespond(5_000)).isFalse();
        assertThat(recovery.begin(9_000)).isNull();
        assertThat(recovery.complete(slow,"OFFERED",true,10_000,9_500)).isTrue();
        assertThat(recovery.canRespond(9_500)).isTrue();

        var last=recovery.begin(10_000);
        assertThat(last.deadline()).isEqualTo(15_000);
        assertThat(recovery.expire(15_000)).isSameAs(last);
        assertThat(recovery.complete(last,"OFFERED",true,4_000,15_000)).isFalse();
        assertThat(recovery.canRespond(15_000)).isFalse();
        assertThat(recovery.begin(15_000)).isNull();
        assertThat(recovery.begin(30_000)).isNull();
    }

    @Test void retryAfterAndBackoffKeepActionsOffAndObeyOfferTtl() {
        var recovery=new Recovery();
        recovery.observe("OFFERED",true,15_000,0,0);
        var failed=recovery.begin(5_000);
        recovery.failed(failed,5_200,5_800);
        assertThat(recovery.canRespond(5_200)).isFalse();
        assertThat(recovery.begin(10_999)).isNull();
        var retry=recovery.begin(11_000);
        assertThat(retry.deadline()).isEqualTo(15_000);
        recovery.failed(retry,11_100,0);
        assertThat(recovery.begin(14_999)).isNull();
        assertThat(recovery.begin(15_000)).isNull();
    }

    @Test void timedOutGetUsesTheRemainingRetryWindowAndKeepsActionsOff() {
        var recovery=new Recovery();
        recovery.observe("OFFERED",true,15_000,0,0);
        var timedOut=recovery.begin(5_000);
        recovery.failed(timedOut,timedOut.deadline(),0);
        assertThat(recovery.complete(timedOut,"OFFERED",true,10_000,10_500)).isFalse();
        assertThat(recovery.canRespond(10_500)).isFalse();
        assertThat(recovery.begin(11_999)).isNull();
        var retry=recovery.begin(12_000);
        assertThat(recovery.complete(retry,"OFFERED",true,3_000,13_000)).isTrue();
        assertThat(recovery.canRespond(13_000)).isTrue();
    }

    @Test void idleOfflineAndSessionReplacementDoNotScheduleOfferRequests() {
        var recovery=new Recovery();
        assertThat(recovery.begin(0)).isNull();
        assertThat(recovery.begin(1_800_000)).isNull();
        recovery.observe("OFFERED",true,15_000,0,0);
        var oldFlight=recovery.begin(5_000);
        recovery.stop();
        assertThat(recovery.canRespond(5_500)).isFalse();
        assertThat(recovery.complete(oldFlight,"OFFERED",true,9_000,6_000)).isFalse();
        assertThat(recovery.begin(30_000)).isNull();
    }

    /** Reference for one known, owned offer in the session coordinator. Values use elapsed milliseconds. */
    static final class Recovery {
        static final long INTERVAL=5_000;
        private long expiresAt,verifiedUntil,nextAt;
        private int failures;
        private boolean tracking,actionable;
        private Flight inFlight;

        void observe(String status,boolean actionable,long remainingAtServer,long startedAt,long now) {
            long expiry=startedAt+remainingAtServer;
            if(!status.equals("OFFERED") || expiry<=now) {stop();return;}
            expiresAt=tracking?Math.min(expiresAt,expiry):expiry;
            tracking=true;
            this.actionable=actionable;
            verifiedUntil=startedAt+INTERVAL;
            nextAt=verifiedUntil;
            failures=0;
        }

        Flight begin(long now) {
            if(!tracking || now>=expiresAt || now<nextAt || inFlight!=null) return null;
            inFlight=new Flight(now,Math.min(now+INTERVAL,expiresAt));
            return inFlight;
        }

        boolean complete(Flight flight,String status,boolean actionable,long remainingAtServer,long now) {
            if(inFlight!=flight || now>=expiresAt) return false;
            if(now>=flight.deadline()) {failed(flight,now,0);return false;}
            inFlight=null;
            observe(status,actionable,remainingAtServer,flight.startedAt(),now);
            return true;
        }

        void failed(Flight flight,long now,long retryAfterMillis) {
            if(inFlight!=flight) return;
            inFlight=null;
            actionable=false;
            long backoff=switch(++failures) {case 1 -> 2_000;case 2 -> 4_000;default -> INTERVAL;};
            nextAt=Math.max(flight.startedAt()+INTERVAL,now+Math.max(backoff,retryAfterMillis));
        }

        boolean canRespond(long now) {return tracking && actionable && now<expiresAt && now<verifiedUntil;}

        Flight expire(long now) {
            if(!tracking || now<expiresAt) return null;
            var cancelled=inFlight;
            stop();
            return cancelled;
        }

        void stop() {tracking=false;actionable=false;inFlight=null;}
        record Flight(long startedAt,long deadline) { }
    }
}
