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
import org.springframework.mail.javamail.MimeMessageHelper;
import jakarta.mail.MessagingException;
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
    private final VerificationCodes codes;
    private final String sender;

    public IdentityEmailDispatcher(IdentityRepository repository, TokenSecrets tokens,
            TransactionTemplate transactions, JavaMailSender mail, Clock clock,
            @Value("${taxido.identity.delivery-enabled:false}") boolean enabled, PasswordResetRepository resets,
            VerificationCodes codes,@Value("${taxido.identity.mail-from:no-reply@taxido.local}") String sender) {
        this.repository = repository;
        this.tokens = tokens;
        this.transactions = transactions;
        this.mail = mail;
        this.clock = clock;
        this.enabled = enabled;
        this.resets = resets;
        this.codes=codes;
        this.sender=sender;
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
        if(!codes.available()) return false;
        var delivery = transactions.execute(status -> repository.claimDelivery(codes, clock.instant()));
        if (delivery == null || delivery.isEmpty()) {
            return false;
        }
        try {
            var job=delivery.get();
            var message=mail.createMimeMessage();
            var helper=new MimeMessageHelper(message,true,"UTF-8");
            helper.setFrom(sender);
            helper.setTo(job.email());
            helper.setSubject("TAXIDO – Overenie e-mailovej adresy");
            helper.setText("TAXIDO – Overte svoj e-mail\n\n"+job.code()+"\n\nKód platí 10 minút od vydania a možno ho použiť iba raz. "
                    +"Ak ste registráciu nevyžiadali, túto správu môžete ignorovať.","""
                    <!doctype html><html lang="sk"><body style="margin:0;background:#F7F6F2;color:#15262D;font-family:Arial,sans-serif;padding:24px">
                    <main style="max-width:520px;margin:auto;background:#ffffff;border-top:4px solid #F97848;padding:32px">
                    <p style="font-size:24px;font-weight:bold">TAXIDO</p><h1 style="font-size:24px">Overte svoj e-mail</h1>
                    <p>Váš jednorazový overovací kód:</p><p style="font-size:36px;letter-spacing:8px;font-weight:bold">%s</p>
                    <p>Kód platí 10 minút od vydania. Z bezpečnostných dôvodov ho s nikým nezdieľajte.</p>
                    <p>Ak ste registráciu nevyžiadali, túto správu môžete ignorovať.</p></main></body></html>
                    """.formatted(job.code()));
            // The queue/hash commit precedes SMTP; no network call holds DB locks.
            mail.send(message);
            transactions.executeWithoutResult(status -> repository.confirmDelivery(
                    job.challengeId(), job.hash(), clock.instant()));
        } catch (MailException | MessagingException exception) {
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
        message.setFrom(sender);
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
        message.setFrom(sender);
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
