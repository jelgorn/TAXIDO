package eu.taxido.backend.payments.api;

import eu.taxido.backend.payments.application.GoPayNotifications;
import eu.taxido.backend.payments.application.PaymentException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class GoPayNotificationController {
    private final GoPayNotifications notifications;
    private final java.util.function.LongSupplier clock;
    private long minute=-1;private int received;
    @org.springframework.beans.factory.annotation.Autowired
    public GoPayNotificationController(GoPayNotifications notifications) {this(notifications,System::currentTimeMillis);}
    GoPayNotificationController(GoPayNotifications notifications,java.util.function.LongSupplier clock) {this.notifications=notifications;this.clock=clock;}
    @GetMapping("/api/v1/payments/gopay/notifications")
    ResponseEntity<Void> receive(HttpServletRequest request) {
        if(!request.getMethod().equals("GET"))throw failure(HttpStatus.METHOD_NOT_ALLOWED);
        if(!admit())throw failure(HttpStatus.TOO_MANY_REQUESTS);
        var parameters=request.getParameterMap();
        if(request.getContentLengthLong()>0 || request.getHeader("Transfer-Encoding")!=null || request.getQueryString()==null || request.getQueryString().length()>64
                || parameters.size()!=1 || !parameters.containsKey("id") || parameters.get("id").length!=1
                || !parameters.get("id")[0].matches("[1-9][0-9]{0,18}"))throw failure(HttpStatus.BAD_REQUEST);
        long id;
        try {id=Long.parseLong(parameters.get("id")[0]);}catch(NumberFormatException invalid) {throw failure(HttpStatus.BAD_REQUEST);}
        notifications.received(id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).build();
    }
    private synchronized boolean admit() {
        long current=clock.getAsLong()/60000;
        if(current!=minute) {minute=current;received=0;}
        if(received>=600)return false;received++;return true;
    }
    private static PaymentException failure(HttpStatus status) {return new PaymentException(status,"INVALID_GOPAY_NOTIFICATION","Notification was not accepted.");}
}
