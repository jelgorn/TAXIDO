package eu.taxido.backend.identity.infrastructure;

import java.time.Clock;

import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.identity.repository.PasswordResetRepository;
import eu.taxido.backend.identity.repository.RegistrationRepository;
import eu.taxido.backend.identity.application.IdentityRateLimiter;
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
    private final RegistrationRepository registrations;
    private final IdentityRateLimiter limiter;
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
            VerificationCodes codes,@Value("${taxido.identity.mail-from:no-reply@taxido.local}") String sender, PasswordResetLinks links,
            RegistrationRepository registrations, IdentityRateLimiter limiter) {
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
        this.registrations = registrations;
        this.limiter = limiter;
    }

    @EventListener(ContextClosedEvent.class)
    void stopDelivery() {
        stopping = true;
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 1000, scheduler = "identityMailScheduler")
    public void dispatchScheduled() {
        if (enabled) deliverBatch();
    }

    public void deliverBatch() {
        // Several per run: a flood that uses up the hourly budget must not keep an honest code waiting for minutes.
        for (int i = 0; i < 10 && !stopping; i++) {
            boolean sent = deliverNext();
            if (!stopping) sent |= deliverPasswordReset();
            if (!stopping) sent |= deliverPasswordChangeNotice();
            if (!sent) return;
        }
    }

    public boolean deliverNext() {
        if (!codes.available()) return false;
        var now = clock.instant();
        String code = codes.generate();
        var claimed = transactions.execute(status -> {
            var delivery = registrations.claim(now);
            // The queue/hash commit precedes SMTP; no network call holds DB locks.
            delivery.filter(job -> !job.taken()).ifPresent(job -> registrations.issueCode(job.id(),
                    codes.hash(job.id(), job.email(), code), now.plusSeconds(600)));
            return delivery;
        });
        if (claimed == null || claimed.isEmpty()) return false;
        var job = claimed.get();
        try {
            if (!job.taken()) {
                send(job.email(), "TAXIDO – Overenie e-mailovej adresy", "TAXIDO – Overte svoj e-mail\n\n" + code
                        + "\n\nKód platí 10 minút od vydania a možno ho použiť iba raz. "
                        + "Ak ste registráciu nevyžiadali, túto správu môžete ignorovať.",
                        emailHtml("Overte svoj e-mail", """
                        Váš jednorazový overovací kód:</p><p style="font-size:36px;letter-spacing:8px;font-weight:bold">%s</p>
                        <p>Kód platí 10 minút od vydania. Z bezpečnostných dôvodov ho s nikým nezdieľajte.</p>
                        <p>Ak ste registráciu nevyžiadali, túto správu môžete ignorovať.""".formatted(code)));
            } else if (limiter.noticeDue(job.email())) {
                String text = "S touto adresou už máte účet TAXIDO. Prihláste sa svojím heslom, alebo si ho na prihlasovacej "
                        + "obrazovke obnovte. Ak ste registráciu nevyžiadali, nemusíte robiť nič – na účte sa nič nezmenilo.";
                send(job.email(), "TAXIDO – Účet už existuje", "TAXIDO – Účet už existuje\n\n" + text,
                        emailHtml("Účet už existuje", text));
                limiter.noticeSent(job.email());
            }
            transactions.executeWithoutResult(status -> registrations.delivered(job.id(), now));
        } catch (MailException | MessagingException exception) {
            // Claim already recorded the bounded retry. Never log recipient/body/provider exception.
            log.warn("Registration email delivery failed; a bounded retry remains queued");
        }
        return true;
    }

    private void send(String recipient, String subject, String text, String html) throws MessagingException {
        var message = mail.createMimeMessage();
        var helper = new MimeMessageHelper(message, true, "UTF-8");
        helper.setFrom(sender);
        helper.setTo(recipient);
        helper.setSubject(subject);
        helper.setText(text, html);
        mail.send(message);
    }

    @Scheduled(fixedDelay = 3600000, initialDelay = 3600000, scheduler = "taskScheduler")
    public void cleanupExpiredRecords() {
        transactions.executeWithoutResult(status -> repository.cleanup(clock.instant()));
        transactions.executeWithoutResult(status -> resets.cleanup(clock.instant()));
        transactions.executeWithoutResult(status -> registrations.cleanup(clock.instant()));
    }

    public boolean deliverPasswordReset() {
        // A request over the budget stays queued and simply expires unless the budget recovers in time.
        if (!links.available() || !limiter.resetMailAvailable()) return false;
        String token = tokens.generate();
        byte[] hash = tokens.hash(token);
        String link = links.link(token);
        var job = transactions.execute(status -> {
            var claimed = resets.claimReset(hash, clock.instant());
            if (claimed.isPresent()) limiter.resetMailClaimed();
            return claimed;
        });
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
