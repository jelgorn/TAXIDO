package eu.taxido.backend.drivers.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Year;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import eu.taxido.backend.drivers.infrastructure.DriverFileStore;
import eu.taxido.backend.drivers.repository.DriverCustomerProfileRepository;
import eu.taxido.backend.drivers.repository.DriverRegistrationRepository;
import eu.taxido.backend.drivers.repository.DriverRepository;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.identity.application.IdentityService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The signed-in account's own driver profile draft. It is complete or not; completing it grants the DRIVER role
 * with a PENDING driver profile and nothing that would allow driving.
 */
@Service
public class DriverRegistration {
    public enum Kind { PROFILE, LICENCE_FRONT, LICENCE_BACK, VEHICLE }
    static final int DAILY_UPLOADS = 30;
    /** Far longer than any upload or database outage, so a file whose reference is about to be committed is never touched. */
    static final Duration ORPHAN_AGE = Duration.ofHours(24);

    public record Vehicle(String brand, String model, int year, String color, String plate, int seats) {
        @Override public String toString() { return "Vehicle[redacted]"; }
    }
    public record View(String email, String firstName, String lastName, String phone, boolean termsAccepted,
                       Vehicle vehicle, Map<Kind, UUID> files, boolean completed) {
        @Override public String toString() { return "DriverRegistrationView[redacted]"; }
    }
    public record Image(byte[] bytes, String contentType) { }

    private final DriverRegistrationRepository registrations;
    private final DriverRepository drivers;
    private final DriverService driverService;
    private final DriverCustomerProfileRepository customerProfiles;
    private final DriverFileStore store;
    private final IdentityService identity;
    private final IdentityAccountAccess accounts;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public DriverRegistration(DriverRegistrationRepository registrations, DriverRepository drivers, DriverService driverService,
                              DriverCustomerProfileRepository customerProfiles, DriverFileStore store, IdentityService identity,
                              IdentityAccountAccess accounts, TransactionTemplate transactions, Clock clock) {
        this.registrations = registrations; this.drivers = drivers; this.driverService = driverService;
        this.customerProfiles = customerProfiles; this.store = store; this.identity = identity;
        this.accounts = accounts; this.transactions = transactions; this.clock = clock;
    }

    /** Same answer for a new and a taken address; an existing account is never changed here. */
    public void createAccount(String email, String password, String firstName, String lastName, String phone, String address) {
        String first = text(firstName, 50), last = text(lastName, 49), number = phone(phone);
        identity.register(email, password, address).ifPresent(account -> transactions.executeWithoutResult(status -> {
            registrations.lock(account, clock.instant());
            registrations.personal(account, first, last, number, clock.instant());
        }));
    }

    public View view() {
        UUID account = accounts.requireAuthenticatedAccount();
        return transactions.execute(status -> view(account));
    }

    public View personal(String firstName, String lastName, String phone) {
        String first = text(firstName, 50), last = text(lastName, 49), number = phone(phone);
        return write(account -> {
            registrations.personal(account, first, last, number, clock.instant());
            drivers.findByAccountId(account).ifPresent(driver ->
                    customerProfiles.name(driver.id(), first + " " + last, clock.instant()));
        });
    }

    public View vehicle(String brand, String model, Integer year, String color, String plate, Integer seats) {
        if (year == null || year < 1950 || year > Year.now(clock).getValue() + 1 || seats == null || seats < 1 || seats > 8)
            throw invalid();
        String registration = plate == null ? "" : plate.strip().replace(" ", "").replace("-", "").toUpperCase(Locale.ROOT);
        if (!registration.matches("[A-Z0-9]{5,10}")) throw invalid();
        var vehicle = new Vehicle(text(brand, 100), text(model, 100), year, text(color, 80), registration, seats);
        return write(account -> registrations.vehicle(account, vehicle, clock.instant()));
    }

    public View upload(Kind kind, byte[] upload, String contentType) {
        UUID account = accounts.requireAuthenticatedAccount();
        // Counted before decoding, so rejected uploads use the allowance too.
        boolean admitted = Boolean.TRUE.equals(transactions.execute(status -> {
            registrations.lock(account, clock.instant());
            return registrations.admitUpload(account, DAILY_UPLOADS, clock.instant());
        }));
        if (!admitted) throw new DriverException(HttpStatus.TOO_MANY_REQUESTS, "UPLOAD_LIMIT", "Too many uploads. Try again later.");
        boolean profile = kind == Kind.PROFILE;
        byte[] image = DriverUploadImage.reencode(upload, contentType,
                profile ? 720 : kind == Kind.VEHICLE ? 1600 : 2048, profile);
        UUID file = UUID.randomUUID();
        store.write(file, image);
        var applied = new AtomicBoolean();
        try {
            return write(owner -> {
                UUID previous = registrations.files(owner).get(kind);
                registrations.file(owner, kind, file, clock.instant());
                if (profile) drivers.findByAccountId(owner).ifPresent(driver -> publishPhoto(driver.id(), owner, image));
                if (previous != null) afterCommit(() -> store.delete(previous));
                applied.set(true);
            });
        } catch (RuntimeException | Error failure) {
            // A failed commit may still have reached the database, so only a change that never got there is undone
            // here. The orphan cleanup decides about the rest from what the database really refers to.
            if (!applied.get()) store.delete(file);
            throw failure;
        }
    }

    public Image file(Kind kind) {
        UUID account = accounts.requireAuthenticatedAccount();
        UUID file = transactions.execute(status -> registrations.files(account).get(kind));
        return java.util.Optional.ofNullable(file).flatMap(store::read)
                .map(bytes -> new Image(bytes, kind == Kind.PROFILE ? "image/png" : "image/jpeg"))
                .orElseThrow(() -> new DriverException(HttpStatus.NOT_FOUND, "IMAGE_NOT_FOUND", "Photo was not found."));
    }

    public View complete() {
        return write(account -> {
            var draft = registrations.find(account).orElseThrow();
            if (draft.completed()) return;
            var files = storedFiles(account);
            if (draft.firstName() == null || draft.vehicle() == null || !draft.termsAccepted()
                    || files.size() != Kind.values().length) {
                throw new DriverException(HttpStatus.CONFLICT, "REGISTRATION_INCOMPLETE", "Complete every step first.");
            }
            byte[] photo = store.read(files.get(Kind.PROFILE)).orElseThrow(() ->
                    new DriverException(HttpStatus.CONFLICT, "REGISTRATION_INCOMPLETE", "Upload the profile photo again."));
            registrations.completed(account, clock.instant());
            UUID driver = driverService.registerSelf(account);
            customerProfiles.name(driver, draft.firstName() + " " + draft.lastName(), clock.instant());
            publishPhoto(driver, account, photo);
        });
    }

    /** Removes files that no registration refers to: interrupted uploads, unknown commits and failed deletions. */
    public int removeOrphanedFiles() {
        var orphans = store.writtenBefore(clock.instant().minus(ORPHAN_AGE));
        if (orphans.isEmpty()) return 0;
        orphans.removeAll(registrations.referenced(orphans));
        orphans.forEach(store::delete);
        return orphans.size();
    }

    /** A photo whose file is lost counts as missing, so the driver is asked for it again instead of getting stuck. */
    private Map<Kind, UUID> storedFiles(UUID account) {
        var files = registrations.files(account);
        files.values().removeIf(file -> !store.exists(file));
        return files;
    }

    /** The existing path by which a customer sees the assigned driver's photo. */
    private void publishPhoto(UUID driver, UUID account, byte[] png) {
        customerProfiles.image(driver, UUID.randomUUID(), png, account, clock.instant());
    }

    private View write(java.util.function.Consumer<UUID> change) {
        UUID account = accounts.requireAuthenticatedAccount();
        return transactions.execute(status -> {
            accounts.lockExistingAccountForDispatch(account);
            registrations.lock(account, clock.instant());
            change.accept(account);
            return view(account);
        });
    }

    private View view(UUID account) {
        var draft = registrations.find(account).orElse(new DriverRegistrationRepository.Draft(null, null, null, false, null, false));
        return new View(accounts.ownEmail(), draft.firstName(), draft.lastName(), draft.phone(), draft.termsAccepted(),
                draft.vehicle(), storedFiles(account), draft.completed());
    }

    private static void afterCommit(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }

    private static String text(String value, int max) {
        if (value == null || value.strip().isEmpty() || value.strip().length() > max
                || value.codePoints().anyMatch(Character::isISOControl)) throw invalid();
        return value.strip();
    }

    /** E.164 without any claim that the number is verified. */
    private static String phone(String value) {
        String number = value == null ? "" : value.replaceAll("[\\s()/.-]", "");
        if (number.startsWith("00")) number = "+" + number.substring(2);
        if (!number.matches("\\+[1-9][0-9]{7,14}")) throw invalid();
        return number;
    }

    private static DriverException invalid() {
        return new DriverException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Request data is invalid.");
    }
}
