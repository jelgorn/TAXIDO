package eu.taxido.backend.dispatch.application;

import java.util.UUID;
import java.util.function.BooleanSupplier;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.operations.application.OperationsException;
import eu.taxido.backend.operations.application.RideCommands;
import eu.taxido.backend.payments.application.PaymentException;
import org.springframework.stereotype.Component;

@Component
class OperatorRideCommands implements RideCommands {
    private final RideRecovery recovery;
    private final DispatchService dispatch;
    OperatorRideCommands(RideRecovery recovery,DispatchService dispatch) {this.recovery=recovery;this.dispatch=dispatch;}
    @Override public void cancel(UUID id,String expected) {translated(()->recovery.operatorCancel(id,expected));}
    @Override public void releaseAssignment(UUID id,String expected) {translated(()->recovery.operatorRelease(id,expected));}
    @Override public void resumeSearch(UUID id) {translated(()->recovery.operatorResume(id));}
    @Override public void decideHeldPayment(UUID id,boolean capture,String note) {translated(()->dispatch.decideHeldRide(id,capture,note));}
    @Override public void endStuckRide(UUID id,String expected,String reason,String note,String key) {
        translated(()->dispatch.abortByOperator(id,expected,BookingService.AbortReason.valueOf(reason),note,key));
    }
    @Override public boolean releaseUnreachableDriver(UUID id,boolean suspended,BooleanSupplier stillTrue) {
        return recovery.releaseUnreachable(id,suspended?BookingService.ReleaseReason.DRIVER_SUSPENDED
                :BookingService.ReleaseReason.DRIVER_CONNECTION_LOST,stillTrue);
    }
    private void translated(Runnable command) {
        try {command.run();}
        catch(DispatchException failure) {throw new OperationsException(failure.status(),failure.code(),failure.getMessage());}
        catch(PaymentException failure) {throw new OperationsException(failure.status(),failure.code(),failure.getMessage());}
    }
}
