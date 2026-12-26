package eu.taxido.backend.identity.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.repository.AttemptRepository;
import eu.taxido.backend.identity.repository.AttemptRepository.Attempts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Decides who may try a password. Wrong passwords are counted per source, so knowing an e-mail address is not
 * enough to block its owner: the account-wide delay for a distributed attack applies only to devices that have
 * never signed in to the account. Limits and reasons: docs/architecture/backend.md.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class PasswordAttempts {

    static final int CHECKS_PER_ADDRESS = 300;
    static final int FAILURES_PER_ADDRESS = 30;
    static final Duration ADDRESS_WINDOW = Duration.ofMinutes(15);
    static final Backoff ONE_SOURCE = new Backoff(5, Duration.ofHours(1));
    static final Backoff WHOLE_ACCOUNT = new Backoff(10, Duration.ofMinutes(20));
    static final Duration FAILURES_REMEMBERED = Duration.ofHours(24);
    public static final Duration DEVICE_REMEMBERED = Duration.ofDays(90);

    private static final Logger log = LoggerFactory.getLogger(PasswordAttempts.class);
    private final AttemptRepository repository;
    private final TokenSecrets tokens;
    private final Clock clock;

    public PasswordAttempts(AttemptRepository repository, TokenSecrets tokens, Clock clock) {
        this.repository = repository;
        this.tokens = tokens;
        this.clock = clock;
    }

    /** One attempt at a time per address of an account, existing or not. Take it before the account lock. */
    public void serialize(String email) {
        repository.lockEmail(tokens.hash(email));
    }

    /**
     * Call before the password is checked. A refusal writes nothing, so repeating refused requests neither
     * prolongs the delay nor uses up the budget of others behind the same address.
     */
    public Attempt admit(String email, UUID account, LoginSource source) {
        var now = clock.instant();
        byte[] device = source.device() == null ? null : tokens.hash("device:" + source.device());
        boolean known = device != null && account != null && repository.knownDevice(account, device, now);
        byte[] address = tokens.hash(source.address());
        var own = known ? new Counter("LOGIN_FAILED_DEVICE", device, ONE_SOURCE)
                : new Counter("LOGIN_FAILED_SOURCE", source(email, source.address()), ONE_SOURCE);
        var whole = new Counter("LOGIN_FAILED_ACCOUNT", tokens.hash(email), WHOLE_ACCOUNT);
        refuseUntil(now, retryAt(own, now));
        if (!known) {
            refuseUntil(now, retryAt(whole, now));
            var failures = repository.attempts("LOGIN_FAILED_IP", address, now);
            if (failures.attempts() >= FAILURES_PER_ADDRESS) refuseUntil(now, failures.expiresAt());
        }
        var checks = repository.attempts("LOGIN_IP", address, now);
        if (checks.attempts() >= CHECKS_PER_ADDRESS) refuseUntil(now, checks.expiresAt());
        return new Attempt(account, known ? source.device() : null, own, whole, address, now);
    }

    /** The account owner proved control of the e-mail address: trust starts again from this device only. */
    public String resetTo(UUID account, String email, String address) {
        repository.forgetDevices(account);
        repository.clear("LOGIN_FAILED_SOURCE", source(email, LoginSource.network(address)));
        repository.clear("LOGIN_FAILED_ACCOUNT", tokens.hash(email));
        return remember(account);
    }

    private byte[] source(String email, String address) { return tokens.hash(email + "\n" + address); }

    private Instant retryAt(Counter counter, Instant now) {
        return repository.attempts(counter.scope(), counter.subject(), now).retryAt();
    }

    private static void refuseUntil(Instant now, Instant until) {
        if (until != null && until.isAfter(now)) throw IdentityException.rateLimited(Duration.between(now, until));
    }

    /** Registration signs its new account in on this device. */
    public String remember(UUID account) {
        return remember(account, null, clock.instant());
    }

    private String remember(UUID account, String device, Instant now) {
        String token = device == null ? tokens.generate() : device;
        repository.rememberDevice(account, tokens.hash("device:" + token), now, now.plus(DEVICE_REMEMBERED));
        return token;
    }

    record Backoff(int free, Duration longest) {
        /** 1, 2, 4… minutes once the free attempts are used up. */
        Duration after(int failures) {
            if (failures < free) return Duration.ZERO;
            var delay = Duration.ofMinutes(1L << Math.min(failures - free, 10));
            return delay.compareTo(longest) < 0 ? delay : longest;
        }
    }
    private record Counter(String scope, byte[] subject, Backoff backoff) { }

    public final class Attempt {
        private final UUID account;
        private final String device;
        private final Counter own;
        private final Counter whole;
        private final byte[] address;
        private final Instant now;

        private Attempt(UUID account, String device, Counter own, Counter whole, byte[] address, Instant now) {
            this.account = account; this.device = device; this.own = own; this.whole = whole;
            this.address = address; this.now = now;
        }

        /** The caller must commit, otherwise the failure would not count. */
        public void failed() {
            fail(own);
            if (device == null) {
                fail(whole);
                if (repository.count("LOGIN_FAILED_IP", address, now, now.plus(ADDRESS_WINDOW)).attempts() == FAILURES_PER_ADDRESS)
                    log.warn("Security event LOGIN_ADDRESS_LIMITED");
            }
            checked();
        }

        // Counted last: this row is shared by everybody behind the address and must not stay locked while hashing.
        private void checked() { repository.count("LOGIN_IP", address, now, now.plus(ADDRESS_WINDOW)); }

        private void fail(Counter counter) {
            Attempts failures = repository.count(counter.scope(), counter.subject(), now, now.plus(FAILURES_REMEMBERED));
            var delay = counter.backoff().after(failures.attempts());
            // The memory of failures slides, so that waiting out one delay does not start from zero.
            repository.delay(counter.scope(), counter.subject(), delay.isZero() ? null : now.plus(delay), now.plus(FAILURES_REMEMBERED));
            if (!delay.isZero()) log.warn("Security event LOGIN_DELAYED counter={} account={} failures={} seconds={}",
                    counter.scope(), account == null ? "unknown" : account, failures.attempts(), delay.toSeconds());
        }

        /** @return the token by which this device is recognised next time. */
        public String succeeded() {
            String token = remember(account, device, now);
            accepted();
            return token;
        }

        /** The password was right, but nobody is signed in by it. */
        public void accepted() {
            repository.clear(own.scope(), own.subject());
            repository.clear(whole.scope(), whole.subject());
            checked();
        }
    }
}
