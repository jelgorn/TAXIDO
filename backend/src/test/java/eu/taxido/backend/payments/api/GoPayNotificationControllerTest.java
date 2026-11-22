package eu.taxido.backend.payments.api;

import eu.taxido.backend.payments.application.GoPayNotifications;
import eu.taxido.backend.payments.application.PaymentException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GoPayNotificationControllerTest {
    MockHttpServletRequest request(String id) {
        var request=new MockHttpServletRequest("GET","/api/v1/payments/gopay/notifications");request.addParameter("id",id);request.setQueryString("id="+id);return request;
    }
    @Test void onlyStrictBoundedNumericIdHintsAreAccepted() {
        var service=mock(GoPayNotifications.class);var controller=new GoPayNotificationController(service,()->0);
        for(String id:new String[]{"0","-1","01","30001&state=PAID","../payments","9999999999999999999",""})
            assertThatThrownBy(()->controller.receive(request(id))).isInstanceOfSatisfying(PaymentException.class,e->assertThat(e.status().value()).isEqualTo(400));
        var duplicate=request("30001");duplicate.addParameter("id","30002");
        assertThatThrownBy(()->controller.receive(duplicate)).isInstanceOf(PaymentException.class);
        var forged=request("30001");forged.addParameter("state","PAID");
        assertThatThrownBy(()->controller.receive(forged)).isInstanceOf(PaymentException.class);
        verifyNoInteractions(service);
    }
    @Test void bodyAndHeadRequestsCannotScheduleWork() {
        var service=mock(GoPayNotifications.class);var controller=new GoPayNotificationController(service,()->0);
        var body=request("30001");body.setContent("state=PAID".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThatThrownBy(()->controller.receive(body)).isInstanceOf(PaymentException.class);
        var head=request("30001");head.setMethod("HEAD");
        assertThatThrownBy(()->controller.receive(head)).isInstanceOfSatisfying(PaymentException.class,e->assertThat(e.status().value()).isEqualTo(405));
        verifyNoInteractions(service);
    }
    @Test void globalRateLimitHasConstantMemoryAndResetsAtTheNextMinute() {
        var time=new java.util.concurrent.atomic.AtomicLong();var service=mock(GoPayNotifications.class);var controller=new GoPayNotificationController(service,time::get);
        for(int n=0;n<600;n++)assertThat(controller.receive(request("30001")).getStatusCode().value()).isEqualTo(200);
        for(int n=0;n<10;n++)assertThatThrownBy(()->controller.receive(request("30001"))).isInstanceOfSatisfying(PaymentException.class,e->assertThat(e.status().value()).isEqualTo(429));
        verify(service,times(600)).received(30001L);
        time.set(60000);assertThat(controller.receive(request("30001")).getStatusCode().value()).isEqualTo(200);
        verify(service,times(601)).received(30001L);
    }
}
