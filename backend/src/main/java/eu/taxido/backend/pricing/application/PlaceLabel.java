package eu.taxido.backend.pricing.application;

/** Descriptive client input only; never an authority for coordinates, routing or price. */
public record PlaceLabel(String name,String formattedAddress,String placeId,String source) {
    public PlaceLabel {
        name=clean(name,200);formattedAddress=clean(formattedAddress,500);placeId=clean(placeId,300);
        if(source==null)source="UNKNOWN";
        if(!java.util.List.of("PLACES","MAP","GPS","MANUAL","UNKNOWN").contains(source))throw invalid();
    }
    public boolean hasGoogleContent() {return "PLACES".equals(source) || placeId!=null;}
    private static String clean(String value,int max) {
        if(value==null)return null;
        value=value.strip();
        if(value.isEmpty() || value.length()>max || value.codePoints().anyMatch(Character::isISOControl))throw invalid();
        return value;
    }
    private static PricingException invalid(){return new PricingException(org.springframework.http.HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Invalid place label.");}
    @Override public String toString(){return "PlaceLabel[redacted]";}
}
