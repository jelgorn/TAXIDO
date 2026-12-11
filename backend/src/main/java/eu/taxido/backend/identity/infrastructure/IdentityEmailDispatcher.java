package eu.taxido.backend.identity.infrastructure;

import java.time.Clock;

import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.identity.repository.PasswordResetRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.mail.MailException;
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
    private final PasswordResetLinks links;
    private volatile boolean stopping;

    public IdentityEmailDispatcher(IdentityRepository repository, TokenSecrets tokens,
            TransactionTemplate transactions, JavaMailSender mail, Clock clock,
            @Value("${taxido.identity.delivery-enabled:false}") boolean enabled, PasswordResetRepository resets,
            VerificationCodes codes,@Value("${taxido.identity.mail-from:no-reply@taxido.local}") String sender, PasswordResetLinks links) {
        this.repository = repository;
        this.tokens = tokens;
        this.transactions = transactions;
        this.mail = mail;
        this.clock = clock;
        this.enabled = enabled;
        this.resets = resets;
        this.codes=codes;
        this.sender=sender;
        this.links=links;
    }

    @EventListener(ContextClosedEvent.class)
    void stopDelivery() {
        stopping = true;
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 1000, scheduler = "identityMailScheduler")
    public void dispatchScheduled() {
        if (enabled && !stopping) {
            deliverNext();
            if (!stopping) deliverPasswordReset();
            if (!stopping) deliverPasswordChangeNotice();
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
                    <!doctype html><html lang="sk"><meta name="viewport" content="width=device-width,initial-scale=1"><body style="margin:0;background:#F8F7F8;color:#262329;font-family:Arial,sans-serif;padding:24px">
                    <main style="max-width:520px;margin:auto;background:#ffffff;border-top:4px solid #664B68;padding:32px">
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

    @Scheduled(fixedDelay = 3600000, initialDelay = 3600000, scheduler = "taskScheduler")
    public void cleanupExpiredRecords() {
        transactions.executeWithoutResult(status -> repository.cleanup(clock.instant()));
        transactions.executeWithoutResult(status -> resets.cleanup(clock.instant()));
    }

    public boolean deliverPasswordReset() {
        if (!links.available()) return false;
        String token = tokens.generate();
        byte[] hash = tokens.hash(token);
        String link = links.link(token);
        var job = transactions.execute(status -> resets.claimReset(hash, clock.instant()));
        if (job == null || job.isEmpty()) return false;
        try {
            var message = mail.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(sender);
            helper.setTo(job.get().email());
            helper.setSubject("TAXIDO – Obnovenie hesla");
            helper.setText("TAXIDO – Obnovenie hesla\n\nOtvorte jednorazový odkaz a nastavte si nové heslo:\n" + link
                    + "\n\nOdkaz použite pred vypršaním platnosti. Ak ste o zmenu nežiadali, správu ignorujte.",
                    emailHtml("Obnovenie hesla", "Kliknite na odkaz a nastavte si nové heslo. Odkaz je jednorazový a platí iba obmedzený čas."
                            + "</p><p><a href=\"" + link + "\" style=\"color:#262329;font-weight:bold\">Nastaviť nové heslo</a></p><p>"
                            + "Ak ste o zmenu nežiadali, správu ignorujte."));
            mail.send(message);
            transactions.executeWithoutResult(status -> resets.resetDelivered(job.get().id(), hash));
        } catch (MailException | MessagingException exception) {
            log.warn("Password reset email delivery failed; bounded retry remains queued");
        }
        return true;
    }

    public boolean deliverPasswordChangeNotice() {
        var job = transactions.execute(status -> resets.claimNotice(clock.instant()));
        if (job == null || job.isEmpty()) return false;
        try {
            var message = mail.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(sender);
            helper.setTo(job.get().email());
            helper.setSubject("TAXIDO – Heslo bolo zmenené");
            String text = "Vaše heslo TAXIDO bolo zmenené a všetky existujúce relácie boli zneplatnené. "
                    + "Ak ste zmenu nevykonali vy, obnovte si heslo a kontaktujte podporu TAXIDO.";
            helper.setText("TAXIDO – Heslo bolo zmenené\n\n" + text, emailHtml("Heslo bolo zmenené", text));
            mail.send(message);
            transactions.executeWithoutResult(status -> resets.noticeDelivered(job.get().id(), clock.instant()));
        } catch (MailException | MessagingException exception) {
            log.warn("Password change notice delivery failed; bounded retry remains queued");
        }
        return true;
    }

    private static String emailHtml(String title, String content) {
        return """
                <!doctype html><html lang="sk"><meta name="viewport" content="width=device-width,initial-scale=1">
                <body style="margin:0;background:#F8F7F8;color:#262329;font-family:Arial,sans-serif;padding:24px">
                <main style="max-width:520px;margin:auto;background:#fff;border-top:4px solid #664B68;padding:24px;overflow-wrap:anywhere">
                <p style="font-size:24px;font-weight:bold">TAXIDO</p><h1 style="font-size:24px">%s</h1><p>%s</p></main></body></html>
                """.formatted(title, content);
    }
}
