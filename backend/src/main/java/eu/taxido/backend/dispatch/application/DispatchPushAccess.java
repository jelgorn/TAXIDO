package eu.taxido.backend.dispatch.application;

import java.util.UUID;
import eu.taxido.backend.notifications.application.PushOfferAccess;
import org.springframework.stereotype.Service;

@Service
public class DispatchPushAccess implements PushOfferAccess {
    private final DispatchService dispatch;
    public DispatchPushAccess(DispatchService dispatch) {this.dispatch=dispatch;}
    @Override public boolean actionable(UUID offerId,UUID driverId,UUID accountId) {return dispatch.pushActionable(offerId,driverId,accountId);}
    @Override public boolean unavailable(UUID offer,UUID driver,UUID account) {return dispatch.pushUnavailable(offer,driver,account);}
    @Override public boolean released(UUID booking,UUID driver,UUID account,String status) {return dispatch.pushReleased(booking,driver,account,status);}
}
