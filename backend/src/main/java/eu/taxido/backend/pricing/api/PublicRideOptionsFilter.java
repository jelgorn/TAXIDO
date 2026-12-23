package eu.taxido.backend.pricing.api;

import java.io.IOException;
import java.util.List;
import eu.taxido.backend.pricing.application.PlaceLabel;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.PublicEstimateAdmission;
import eu.taxido.backend.pricing.domain.RouteRequest;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

/** Registered only inside the exact-path stateless security chain, never as a servlet filter bean. */
public class PublicRideOptionsFilter extends OncePerRequestFilter {
    public static final String PATH="/api/v1/public/ride-options";
    private static final int MAX_BYTES=4096;
    private final PublicEstimateAdmission admission;
    private final ObjectMapper mapper;
    public PublicRideOptionsFilter(PublicEstimateAdmission admission,ObjectMapper mapper) {
        this.admission=admission;this.mapper=mapper.rebuild().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws IOException,ServletException {
        response.setHeader("Cache-Control","no-store");
        if(!"POST".equals(request.getMethod())) {error(response,405,"METHOD_NOT_ALLOWED");return;}
        if(request.getQueryString()!=null) {error(response,400,"INVALID_REQUEST");return;}
        if(request.getHeader("Authorization")!=null || request.getHeader("Cookie")!=null || request.getRequestedSessionId()!=null
                || request.getHeader("X-XSRF-TOKEN")!=null) {error(response,400,"PUBLIC_CREDENTIALS_REJECTED");return;}
        if(request.getContentType()==null || !request.getContentType().split(";",2)[0].strip().equalsIgnoreCase("application/json")) {
            error(response,415,"UNSUPPORTED_MEDIA_TYPE");return;
        }
        if(request.getHeader("Content-Encoding")!=null && !"identity".equalsIgnoreCase(request.getHeader("Content-Encoding"))) {
            error(response,415,"UNSUPPORTED_MEDIA_TYPE");return;
        }
        if(request.getContentLengthLong()>MAX_BYTES) {error(response,413,"REQUEST_TOO_LARGE");return;}
        boolean acquired=false;
        try {
            admission.acquire(request.getRemoteAddr());acquired=true;
            byte[] bytes=request.getInputStream().readNBytes(MAX_BYTES+1);
            if(bytes.length>MAX_BYTES) {error(response,413,"REQUEST_TOO_LARGE");return;}
            try {
                var input=mapper.readValue(bytes,Input.class);
                if(input.stops()!=null && !input.stops().isEmpty()) {error(response,400,"INVALID_REQUEST");return;}
                request.setAttribute("publicRoute",new RouteRequest(input.pickup(),input.dropoff()));
                request.setAttribute("publicRouteLabels",input.labels()==null?List.of():input.labels());
            }
            catch(RuntimeException malformed) {error(response,400,"INVALID_REQUEST");return;}
            chain.doFilter(request,response);
        } catch(PricingException failure) {error(response,failure.status().value(),failure.code());}
        finally {if(acquired) admission.release(response.getStatus()>=500);}
    }
    private record Input(RouteRequest.Point pickup,RouteRequest.Point dropoff,List<Object> stops,List<PlaceLabel> labels) { }
    private void error(HttpServletResponse response,int status,String code) throws IOException {
        response.setStatus(status);response.setContentType("application/json");
        mapper.writeValue(response.getOutputStream(),new PricingExceptionHandler.Error(status,code,"Public estimate request could not be completed."));
    }
}
