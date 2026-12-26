package eu.taxido.backend;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import tools.jackson.databind.ObjectMapper;

/** Creates through the real intent and worker. A 200 response always names the Booking bound to the intent. */
final class GoPayCardFixture {
    @FunctionalInterface interface Post {HttpResponse<String> send(String path,Object body,String key) throws Exception;}
    static HttpResponse<String> create(String quote,String key,UUID owner,Post post,GoPayLifecycle worker,ObjectMapper mapper) throws Exception {
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}"))return post.send("/api/v1/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",quote),key);
        UUID id=UUID.nameUUIDFromBytes((owner+":"+key).getBytes(StandardCharsets.UTF_8));
        var body=Map.of("intentId",id,"quoteId",quote);
        var response=post.send("/api/v1/payment-intents",body,key);
        for(int attempt=0;attempt<10;attempt++) {
            if(response.statusCode()!=200 || !mapper.readTree(response.body()).get("bookingId").isNull())return response;
            worker.runBatch();Thread.sleep(20);
            response=post.send("/api/v1/payment-intents",body,key);
        }
        throw new AssertionError("Payment intent did not create a Booking: "+mapper.readTree(response.body()).get("status"));
    }
    private GoPayCardFixture() { }
}
