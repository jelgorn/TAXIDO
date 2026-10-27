package eu.taxido.backend.notifications.application;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.notifications.infrastructure.RoutingCipher;
import eu.taxido.backend.notifications.repository.PushRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DeviceService {
    private final PushRepository repository;
    private final IdentityAccountAccess accounts;
    private final DriverService drivers;
    private final PushSettings settings;
    private final RoutingCipher cipher;
    private final Clock clock;
    public DeviceService(PushRepository repository,IdentityAccountAccess accounts,DriverService drivers,PushSettings settings,RoutingCipher cipher,Clock clock) {
        this.repository=repository;this.accounts=accounts;this.drivers=drivers;this.settings=settings;this.cipher=cipher;this.clock=clock;
    }
    public record Receipt(UUID registrationId,long generation,boolean active) { }
    @Transactional
    public Receipt register(UUID installation,String application,String environment,UUID context,String token,boolean notificationsEnabled,String installationSecret) {
        UUID account=accounts.requireAuthenticatedAccount();accounts.lockExistingAccountForDispatch(account);
        UUID family=accounts.requireMobileFamily();accounts.requireActiveDriver(account);UUID driver=drivers.me(account).driverId();
        if(!settings.registrationEnabled()) throw failure(HttpStatus.SERVICE_UNAVAILABLE,"REGISTRATION_DISABLED");
        if(!settings.applicationId().equals(application) || !settings.environment().equals(environment) || context==null || installation==null
                || token==null || !token.matches("[A-Za-z0-9_-]{22}") || installationSecret==null || !installationSecret.matches("[A-Za-z0-9_-]{43}")) throw failure(HttpStatus.BAD_REQUEST,"INVALID_DEVICE");
        repository.registrationLock();String hash=cipher.hash(token);
        var prior=repository.installation(application,environment,installation).orElse(null);
        var duplicate=repository.token(hash).orElse(null);
        if(duplicate!=null && (prior==null || !duplicate.id().equals(prior.id()))) throw failure(HttpStatus.CONFLICT,"DEVICE_ROUTING_CONFLICT");
        String secretHash=cipher.hash(installationSecret);
        if(prior!=null && !java.security.MessageDigest.isEqual(prior.installationSecretHash().getBytes(java.nio.charset.StandardCharsets.US_ASCII),secretHash.getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
            throw failure(HttpStatus.CONFLICT,"DEVICE_PROOF_REQUIRED");
        int count=0;
        for(var device:repository.devices(account)) {
            if(Duration.between(device.lastSeen(),clock.instant()).compareTo(Duration.ofDays(30))>=0 || !accounts.activeMobileDriver(account,device.family())) repository.revoke(device.id(),device.generation());
            else if(prior==null || !device.id().equals(prior.id())) count++;
        }
        if(count>=settings.maxDevices()) throw failure(HttpStatus.CONFLICT,"DEVICE_LIMIT");
        UUID id=prior==null?UUID.randomUUID():prior.id();
        boolean same=prior!=null && !prior.revoked() && prior.account().equals(account) && family.equals(prior.family()) && context.equals(prior.context()) && hash.equals(prior.tokenHash());
        long generation=prior==null?1:same?prior.generation():prior.generation()+1;
        repository.save(id,account,driver,family,application,environment,installation,context,generation,hash,cipher.encrypt(token,id+":"+generation),notificationsEnabled,secretHash);
        return new Receipt(id,generation,true);
    }
    @Transactional
    public Receipt revoke(UUID installation) {
        UUID account=accounts.requireAuthenticatedAccount();accounts.lockExistingAccountForDispatch(account);
        accounts.requireMobileFamily();accounts.requireActiveDriver(account);repository.registrationLock();
        var device=repository.installation(settings.applicationId(),settings.environment(),installation).orElse(null);
        if(device==null) return new Receipt(null,0,false);
        if(!device.account().equals(account)) throw failure(HttpStatus.NOT_FOUND,"DEVICE_NOT_FOUND");
        repository.revoke(device.id(),device.generation());return new Receipt(device.id(),device.generation(),false);
    }
    private IdentityException failure(HttpStatus status,String code) {return new IdentityException(status,code,"Device registration could not be completed.");}
}
