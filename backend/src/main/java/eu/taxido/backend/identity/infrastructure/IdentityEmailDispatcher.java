package eu.taxido.backend.identity.infrastructure;

import java.time.Clock;

import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.identity.repository.PasswordResetRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class IdentityEmailDispatcher {

    private static final Logger log = LoggerFactory.getLogger(IdentityEmailDispatcher.class);
    private final IdentityRepository repository;
    private final TokenSecrets tokens;
    private final TransactionTemplate transactions;
    private final JavaMailSender mail;
    private final Clock clock;
    private final boolean enabled;
    private final PasswordResetRepository resets;

    public IdentityEmailDispatcher(IdentityRepository repository, TokenSecrets tokens,
            TransactionTemplate transactions, JavaMailSender mail, Clock clock,
            @Value("${taxido.identity.delivery-enabled:false}") boolean enabled, PasswordResetRepository resets) {
        this.repository = repository;
        this.tokens = tokens;
        this.transactions = transactions;
        this.mail = mail;
        this.clock = clock;
        this.enabled = enabled;
        this.resets = resets;
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 1000)
    public void dispatchScheduled() {
        if (enabled) {
            deliverNext();
            deliverPasswordReset();
            deliverPasswordChangeNotice();
        }
    }

    public boolean deliverNext() {
        String token = tokens.generate();
        byte[] hash = tokens.hash(token);
        var delivery = transactions.execute(status -> repository.claimDelivery(hash, clock.instant()));
        if (delivery == null || delivery.isEmpty()) {
            return false;
        }
        var message = new SimpleMailMessage();
        message.setFrom("no-reply@taxido.local");
        message.setTo(delivery.get().email());
        message.setSubject("TAXIDO - verify your email");
        message.setText("Your single-use verification token (valid for at most 15 minutes):\n"
                + token + "\nIf you did not register, ignore this message.");
        try {
            // The queue/hash commit precedes SMTP; no network call holds DB locks.
            mail.send(message);
            transactions.executeWithoutResult(status -> repository.confirmDelivery(
                    delivery.get().challengeId(), hash, clock.instant()));
        } catch (MailException exception) {
            // Claim already recorded the bounded retry. Never log recipient/body/provider exception.
            log.warn("Verification email delivery failed; a bounded retry remains queued");
        }
        return true;
    }

    @Scheduled(fixedDelay = 3600000, initialDelay = 3600000)
    public void cleanupExpiredRecords() {
        transactions.executeWithoutResult(status -> repository.cleanup(clock.instant()));
        transactions.executeWithoutResult(status -> resets.cleanup(clock.instant()));
    }

    public boolean deliverPasswordReset() {
        String token = tokens.generate();
        byte[] hash = tokens.hash(token);
        var job = transactions.execute(status -> resets.claimReset(hash, clock.instant()));
        if (job == null || job.isEmpty()) return false;
        var message = new SimpleMailMessage();
        message.setFrom("no-reply@taxido.local");
        message.setTo(job.get().email());
        message.setSubject("TAXIDO - password reset");
        message.setText("Your single-use password reset token (use promptly before expiration):\n" + token
                + "\nEnter it in the password reset form. If you did not request this, ignore this message.");
        try {
            mail.send(message);
            transactions.executeWithoutResult(status -> resets.resetDelivered(job.get().id(), hash));
        } catch (MailException exception) {
            log.warn("Password reset email delivery failed; bounded retry remains queued");
        }
        return true;
    }

    public boolean deliverPasswordChangeNotice() {
        var job = transactions.execute(status -> resets.claimNotice(clock.instant()));
        if (job == null || job.isEmpty()) return false;
        var message = new SimpleMailMessage();
        message.setFrom("no-reply@taxido.local");
        message.setTo(job.get().email());
        message.setSubject("TAXIDO - password changed");
        message.setText("Your TAXIDO password was reset and all existing sessions were revoked. "
                + "If you did not make this change, use account recovery and contact TAXIDO support.");
        try {
            mail.send(message);
            transactions.executeWithoutResult(status -> resets.noticeDelivered(job.get().id(), clock.instant()));
        } catch (MailException exception) {
            log.warn("Password change notice delivery failed; bounded retry remains queued");
        }
        return true;
    }
}
