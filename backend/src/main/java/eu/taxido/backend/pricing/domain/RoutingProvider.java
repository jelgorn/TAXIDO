package eu.taxido.backend.pricing.domain;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.annotation.JsonInclude;

public interface RoutingProvider {
    VerifiedRoute route(RouteRequest request);
    default VerifiedRoute ownedQuoteRoute(RouteRequest request, UUID owner) {return route(request);}
    default VerifiedRoute publicRoute(RouteRequest request) {return route(request);}
    default boolean supportsPlaces() {return false;}
    default VerifiedRoute ownedQuoteRoute(RouteRequest request,UUID owner,Map<Integer,String> placeIds) {
        return ownedQuoteRoute(request,owner);
    }
    default VerifiedRoute publicRoute(RouteRequest request,Map<Integer,String> placeIds) {return publicRoute(request);}
    /** Metrics and geography must be resolved by the trusted adapter, never copied from client hints. */
    record VerifiedRoute(RouteRequest request,BigDecimal distanceMeters,BigDecimal durationSeconds,
                         String pickupRegionCode,String pickupMunicipalityCode,String dropoffMunicipalityCode,String provider,String encodedPolyline,
                         @JsonInclude(JsonInclude.Include.NON_NULL) RouteRequest operationalRequest) {
        public VerifiedRoute(RouteRequest request,BigDecimal distanceMeters,BigDecimal durationSeconds,
                             String pickupRegionCode,String pickupMunicipalityCode,String dropoffMunicipalityCode,String provider,String encodedPolyline) {
            this(request,distanceMeters,durationSeconds,pickupRegionCode,pickupMunicipalityCode,dropoffMunicipalityCode,provider,encodedPolyline,null);
        }
        public VerifiedRoute(RouteRequest request,BigDecimal distanceMeters,BigDecimal durationSeconds,
                             String pickupRegionCode,String pickupMunicipalityCode,String dropoffMunicipalityCode,String provider) {
            this(request,distanceMeters,durationSeconds,pickupRegionCode,pickupMunicipalityCode,dropoffMunicipalityCode,provider,null);
        }
        public boolean validFor(RouteRequest expected) {
            return expected.equals(request) && validDistance(distanceMeters) && metric(durationSeconds,"604800")
                    && code(pickupRegionCode) && code(pickupMunicipalityCode) && code(dropoffMunicipalityCode)
                    && provider!=null && provider.matches("[A-Za-z0-9_-]{1,64}");
        }
        public boolean outsideMunicipality() {
            return !pickupMunicipalityCode.equals(dropoffMunicipalityCode) || distanceMeters.compareTo(new BigDecimal("20000"))>=0;
        }
        public boolean nationwide() {
            return "google_nationwide".equals(provider) || "fixture_google_nationwide".equals(provider);
        }
        /** A real Google route or its isolated fixture; its metrics and geometry must not be kept. */
        public boolean google() {
            return provider.startsWith("google_") || "fixture_google_nationwide".equals(provider);
        }
        public VerifiedRoute withoutMetrics() {
            return new VerifiedRoute(request,null,null,pickupRegionCode,pickupMunicipalityCode,
                    dropoffMunicipalityCode,provider,null,operationalRequest);
        }
        public RouteRequest operationalPoints() {
            return operationalRequest==null?request:operationalRequest;
        }
        public VerifiedRoute withOperationalRequest(RouteRequest operational) {
            return new VerifiedRoute(request,distanceMeters,durationSeconds,pickupRegionCode,pickupMunicipalityCode,
                    dropoffMunicipalityCode,provider,encodedPolyline,operational);
        }
        static boolean validDistance(BigDecimal value) {return metric(value,"10000000");}
        private static boolean metric(BigDecimal value,String maximum) {
            return value!=null && value.signum()>0 && value.compareTo(new BigDecimal(maximum))<=0 && value.stripTrailingZeros().scale()<=3;
        }
        private boolean code(String value) { return value!=null && value.matches("[A-Z0-9_-]{1,32}"); }
        @Override public String toString() { return "VerifiedRoute[redacted]"; }
    }
}
