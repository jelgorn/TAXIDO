package eu.taxido.backend.drivers.application;

import java.util.UUID;
import java.util.Optional;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Clock;
import java.time.Instant;
import javax.imageio.ImageIO;
import eu.taxido.backend.drivers.repository.DriverCustomerProfileRepository;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class DriverCustomerProfile {
    private final DriverCustomerProfileRepository repository;
    private final DriverService drivers;
    private final IdentityAccountAccess accounts;
    private final Clock clock;
    public DriverCustomerProfile(DriverCustomerProfileRepository repository,DriverService drivers,IdentityAccountAccess accounts,Clock clock){this.repository=repository;this.drivers=drivers;this.accounts=accounts;this.clock=clock;}
    @Transactional
    public DriverView onboard(UUID account,String displayName){
        var driver=drivers.onboard(account);
        return displayName==null ? driver : driver.withUpdatedAt(updateName(driver.driverId(),displayName));
    }
    public Profile administration(UUID driver){accounts.requireAdministrator();drivers.administration(driver);return repository.profile(driver);}
    public DriverView own(UUID account,RatingReader ratings) {
        var driver=drivers.me(account);
        var profile=repository.profile(driver.driverId());
        var rating=ratings.read(driver.driverId());
        return driver.withCustomerProfile(profile.displayName(),profile.imageId()!=null,rating);
    }
    /** Display metadata for a DriverView returned by the authorized readiness read in the same transaction. */
    public RealtimeProfile realtimeProfile(DriverView owner) {
        var profile=repository.profile(owner.driverId());
        return new RealtimeProfile(profile.displayName(),profile.imageId()==null?null:"/api/v1/drivers/me/profile-image");
    }
    public record RealtimeProfile(String displayName,String profileImageReference) { }
    public byte[] ownImage(UUID account) {
        var driver=drivers.me(account);
        return Optional.ofNullable(repository.profile(driver.driverId()).imageId()).flatMap(repository::image)
                .orElseThrow(()->new DriverException(HttpStatus.NOT_FOUND,"IMAGE_NOT_FOUND","Driver image was not found."));
    }
    public interface RatingReader { Rating read(UUID driver); }
    public record Rating(java.math.BigDecimal average,long count) { }
    @Transactional
    public void name(UUID driver,String name){
        accounts.requireAdministrator();drivers.administration(driver);
        updateName(driver,name);
    }
    private Instant updateName(UUID driver,String name){
        if(name==null || name.isBlank() || name.strip().length()>100 || name.codePoints().anyMatch(Character::isISOControl))throw invalid();
        return repository.name(driver,name.strip(),clock.instant());
    }
    @Transactional
    public void upload(UUID driver,byte[] bytes){
        UUID actor=accounts.requireAdministrator();drivers.administration(driver);
        repository.image(driver,UUID.randomUUID(),sanitizeImage(bytes),actor,clock.instant());
    }
    public record Profile(String displayName,UUID imageId){@Override public String toString(){return "Profile[redacted]";}}
    public Optional<byte[]> image(UUID id){return repository.image(id);}
    static byte[] sanitizeImage(byte[] bytes){
        if(bytes==null || bytes.length==0 || bytes.length>524288)throw invalid();
        try(var input=new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))){
            var readers=ImageIO.getImageReaders(input);
            if(!readers.hasNext())throw invalid();
            var reader=readers.next();
            try {
                reader.setInput(input,true,true);
                if(!java.util.List.of("png","jpeg").contains(reader.getFormatName().toLowerCase(java.util.Locale.ROOT))
                    || reader.getWidth(0)>1024 || reader.getHeight(0)>1024)throw invalid();
                var image=reader.read(0);var output=new ByteArrayOutputStream();
                ImageIO.write(image,"png",output);
                if(output.size()>2097152)throw invalid();
                return output.toByteArray();
            } finally {reader.dispose();}
        } catch(java.io.IOException | IllegalArgumentException failure){throw invalid();}
    }
    private static DriverException invalid(){return new DriverException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","A valid display name or PNG/JPEG image (512 KiB, 1024 pixels maximum) is required.");}
}
