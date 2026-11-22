package eu.taxido.backend.dispatch.infrastructure;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Dispatch-only origin; never inherits fare routing or Google credentials. */
@ConfigurationProperties("taxido.dispatch.automatic.osrm")
public record OsrmDispatchSettings(@DefaultValue("") String baseUrl,@DefaultValue("") String allowedAddresses,
        @DefaultValue("false") boolean allowLoopback,@DefaultValue("100") int maxSnapMeters) {
    public OsrmDispatchSettings {
        if(maxSnapMeters<1 || maxSnapMeters>1000) throw new IllegalArgumentException("Invalid dispatch OSRM snap limit");
    }
    URI origin() {
        try {
            var uri=URI.create(baseUrl);String host=uri.getHost();
            if(host==null || !host.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")
                    || !List.of("http","https").contains(uri.getScheme()) || uri.getUserInfo()!=null || uri.getRawQuery()!=null || uri.getRawFragment()!=null
                    || !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/")) || uri.getPort()<1 || uri.getPort()>65535
                    || !Arrays.stream(allowedAddresses.split(",")).map(String::strip).toList().contains(host)) throw new IllegalArgumentException();
            int[] ip=Arrays.stream(host.split("\\.")).mapToInt(Integer::parseInt).toArray();for(int octet:ip) if(octet>255) throw new IllegalArgumentException();
            boolean privateAddress=ip[0]==10 || (ip[0]==172 && ip[1]>=16 && ip[1]<=31) || (ip[0]==192 && ip[1]==168);
            if(!privateAddress && !(allowLoopback && host.equals("127.0.0.1"))) throw new IllegalArgumentException();return uri;
        } catch(RuntimeException invalid) {throw new IllegalArgumentException("Dispatch OSRM requires an explicitly allowed private IPv4 service origin");}
    }
    @Override public String toString() {return "OsrmDispatchSettings[redacted]";}
}
