package eu.taxido.backend.pricing.application;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** Point provenance. A PLACES label with an ID selects Routes by ID; without it the coordinate is authoritative. */
public record PlaceLabel(String name,String formattedAddress,String placeId,String source) {
    public PlaceLabel {
        name=clean(name,200);formattedAddress=clean(formattedAddress,500);placeId=clean(placeId,300);
        if(source==null)source="UNKNOWN";
        if(!java.util.List.of("PLACES","MAP","GPS","MANUAL","UNKNOWN").contains(source))throw invalid();
    }
    public boolean hasGoogleContent() {return "PLACES".equals(source) || placeId!=null;}
    public boolean temporaryPlace() {return "PLACES".equals(source) && placeId==null && name==null && formattedAddress==null;}
    static Map<Integer,String> routingIds(List<PlaceLabel> labels,int points,boolean allowed) {
        if(labels==null || !labels.isEmpty() && labels.size()!=points) throw invalid();
        var ids=new HashMap<Integer,String>();
        for(int i=0;i<labels.size();i++) {
            var label=labels.get(i);
            if(label==null) throw invalid();
            if(!label.hasGoogleContent()) continue;
            if(!allowed || !"PLACES".equals(label.source()) || label.name()!=null || label.formattedAddress()!=null) {
                throw new PricingException(HttpStatus.UNPROCESSABLE_CONTENT,"ROUTE_POINT_SOURCE_UNSUPPORTED",
                        "This Places input is unavailable. Use device location or select an independent map point.");
            }
            if(label.placeId()!=null) {
                if(!label.placeId().matches("[A-Za-z0-9_-]+")) throw invalid();
                ids.put(i,label.placeId());
            }
        }
        return Map.copyOf(ids);
    }
    PlaceLabel withoutPlaceId() {return placeId==null?this:new PlaceLabel(null,null,null,source);}
    private static String clean(String value,int max) {
        if(value==null)return null;
        value=value.strip();
        if(value.isEmpty() || value.length()>max || value.codePoints().anyMatch(Character::isISOControl))throw invalid();
        return value;
    }
    private static PricingException invalid(){return new PricingException(org.springframework.http.HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Invalid place label.");}
    @Override public String toString(){return "PlaceLabel[redacted]";}
}
