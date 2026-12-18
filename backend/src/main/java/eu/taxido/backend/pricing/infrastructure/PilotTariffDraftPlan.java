package eu.taxido.backend.pricing.infrastructure;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import eu.taxido.backend.pricing.domain.RouteRequest.Point;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Offline request generator only: no Spring bean, database, HTTP client or activation. */
public final class PilotTariffDraftPlan {
    private PilotTariffDraftPlan() { }

    public static List<DraftRequest> generate(Path ratesFile,PilotCoverage coverage,Point approvedAnchor,
                                             long version,Instant from,Instant until) throws java.io.IOException {
        return generate(ratesFile,coverage.resolve(approvedAnchor).regionCode(),version,from,until);
    }

    public static List<DraftRequest> generateNationwide(Path ratesFile,long version,Instant from,Instant until) throws java.io.IOException {
        return generate(ratesFile,null,version,from,until);
    }

    private static List<DraftRequest> generate(Path ratesFile,String region,long version,Instant from,Instant until) throws java.io.IOException {
        if(version<1 || from==null || until==null || !until.isAfter(from)
                || !from.equals(from.truncatedTo(java.time.temporal.ChronoUnit.MICROS))
                || !until.equals(until.truncatedTo(java.time.temporal.ChronoUnit.MICROS)))
            throw new IllegalArgumentException("Explicit version and microsecond-precision validity are required.");
        byte[] bytes;
        try(var input=Files.newInputStream(ratesFile)) {bytes=input.readNBytes(16385);}
        if(bytes.length>16384) throw new IllegalArgumentException("Pilot rate configuration is too large.");
        var mapper=JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
        var rates=mapper.readValue(bytes,Rate[].class);
        var categories=Set.of("ECONOMY","BUSINESS","FIRST_CLASS","XX7");
        if(rates==null || rates.length!=4 || Arrays.stream(rates).anyMatch(r->r==null || r.vehicleCategory()==null)
                || !Arrays.stream(rates).map(Rate::vehicleCategory).collect(java.util.stream.Collectors.toSet()).equals(categories))
            throw new IllegalArgumentException("Exactly one rate per supported category is required.");
        return Arrays.stream(rates).map(r->{
            amount(r.perKmNet());amount(r.minimumNet());amount(r.vatPercent());
            if(r.perKmNet().signum()==0 || r.vatPercent().compareTo(new BigDecimal("100"))>0)
                throw new IllegalArgumentException("Invalid pilot rate or VAT.");
            return new DraftRequest(version,region,"TAXI",r.vehicleCategory(),"EUR",r.perKmNet(),r.perKmNet(),r.minimumNet(),r.vatPercent(),from,until);
        }).toList();
    }
    private static void amount(BigDecimal value) {
        if(value==null || value.signum()<0 || value.scale()>4 || value.compareTo(new BigDecimal("100000000"))>=0)
            throw new IllegalArgumentException("Invalid pilot amount.");
    }
    public static void main(String[] args) throws Exception {
        var mapper=JsonMapper.builder().build();
        var plan=switch(args.length) {
            case 4 -> generateNationwide(Path.of(args[0]),Long.parseLong(args[1]),Instant.parse(args[2]),Instant.parse(args[3]));
            case 7 -> generate(Path.of(args[0]),new PilotCoverage(Path.of(args[1]),mapper),
                    new Point(new BigDecimal(args[2]),new BigDecimal(args[3])),Long.parseLong(args[4]),Instant.parse(args[5]),Instant.parse(args[6]));
            default -> throw new IllegalArgumentException("Usage: rates.json [coverage.json anchorLatitude anchorLongitude] version validFrom validUntil");
        };
        System.out.println(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(plan));
    }
    public record Rate(String vehicleCategory,BigDecimal perKmNet,BigDecimal minimumNet,BigDecimal vatPercent) { }
    public record DraftRequest(long versionNumber,String regionCode,String serviceType,String vehicleCategory,String currency,
                               BigDecimal perKmNet,BigDecimal outsidePerKmNet,BigDecimal minimumNet,BigDecimal vatPercent,
                               Instant validFrom,Instant validUntil) { }
}
