package eu.taxido.backend;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import tools.jackson.databind.ObjectMapper;

/** Creates through the real intent/worker, then obtains the actual immutable Booking receipt. */
final class GoPayCardFixture {
    @FunctionalInterface interface Post {HttpResponse<String> send(String path,Object body,String key) throws Exception;}
    static HttpResponse<String> create(String quote,String key,UUID owner,Post post,GoPayLifecycle worker,ObjectMapper mapper) throws Exception {
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}"))return post.send("/api/v1/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",quote),key);
        UUID id=UUID.nameUUIDFromBytes((owner+":"+key).getBytes(StandardCharsets.UTF_8));
        var response=post.send("/api/v1/payment-intents",Map.of("intentId",id,"quoteId",quote),key);
        if(response.statusCode()!=200)return response;
        for(int attempt=0;attempt<10;attempt++) {worker.runBatch();if(attempt>=1) {
            var receipt=post.send("/api/v1/bookings",Map.of("quoteId",quote,"paymentMethod","CARD"),id.toString());
            if(receipt.statusCode()==201)return receipt;
        }Thread.sleep(20);}
        return post.send("/api/v1/bookings",Map.of("quoteId",quote,"paymentMethod","CARD"),id.toString());
    }
    private GoPayCardFixture() { }
}
