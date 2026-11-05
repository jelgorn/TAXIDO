package eu.taxido.backend.notifications.infrastructure;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

/** Test classpath only; production has no arbitrary provider URL or fake push mode. */
public final class FcmContractAdapter {
    public static FcmHttpProvider create(String endpoint,Duration timeout) {
        var uri=URI.create(endpoint);
        if(!uri.getHost().equals("127.0.0.1") || !uri.getScheme().equals("http")) throw new IllegalArgumentException("Loopback fixture required");
        return new FcmHttpProvider(uri,"eu.taxido.mobile.debug",timeout,()->"isolated-synthetic-oauth");
    }
    public static FcmHttpProvider create(String endpoint,Duration timeout,Supplier<String> accessToken,ExecutorService execution) {
        var uri=URI.create(endpoint);
        if(!uri.getHost().equals("127.0.0.1") || !uri.getScheme().equals("http")) throw new IllegalArgumentException("Loopback fixture required");
        return new FcmHttpProvider(uri,"eu.taxido.mobile.debug",timeout,accessToken,execution);
    }
}
