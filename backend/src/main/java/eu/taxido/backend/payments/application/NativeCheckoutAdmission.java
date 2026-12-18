package eu.taxido.backend.payments.application;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.UUID;
import eu.taxido.backend.payments.infrastructure.GoPayConfiguration;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

/** Selects a database-approved budget for new consent. Accepted work has its own durable lifecycle. */
@Component
public class NativeCheckoutAdmission {
    private final GoPayConfiguration config;
    private final PaymentIntentRepository intents;
    private final ObjectMapper json;

    public NativeCheckoutAdmission(GoPayConfiguration config, PaymentIntentRepository intents, ObjectMapper json) {
        this.config=config;
        this.intents=intents;
        this.json=json;
    }

    public record Approval(UUID budgetId, String reference) { }

    private Approval read() {
        if (!config.checkoutEnabled() || !"SANDBOX".equals(config.environment()) || config.scenarioAJournal()!=null
                || config.approvedQuoteId()!=null || config.nativeAdmissionFile()==null) return null;
        try (var input=Files.newInputStream(config.nativeAdmissionFile(),LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes=input.readNBytes(1025);
            if (bytes.length>1024) return null;
            var root=json.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(bytes);
            if (!root.isObject() || root.size()!=2 || !root.path("budgetId").isString()
                    || !root.path("approvalReference").isString()) return null;
            String reference=root.get("approvalReference").asString();
            UUID budget=UUID.fromString(root.get("budgetId").asString());
            if (!budget.toString().equals(root.get("budgetId").asString())
                    || !reference.matches("[A-Za-z0-9_./:-]{8,80}")) return null;
            return new Approval(budget,reference);
        } catch (java.io.IOException | RuntimeException invalid) {
            return null;
        }
    }

    public boolean available(UUID owner) {
        return eligible(owner)!=null;
    }

    public Approval require(UUID owner) {
        var approval=eligible(owner);
        if (approval==null) throw denied();
        if (intents.unresolvedCheckout(owner)) {
            throw new PaymentException(HttpStatus.CONFLICT,"PAYMENT_RECOVERY_REQUIRED","Resolve the original checkout before starting another.");
        }
        return approval;
    }

    private Approval eligible(UUID owner) {
        if (config.localSandboxCheckout()) {
            return intents.eligibleSandboxBudget(null,null,config.merchantGoId(),owner)
                    .map(budget->new Approval(budget.id(),budget.reference())).orElse(null);
        }
        var approval=read();
        if (approval==null) return null;
        return intents.eligibleSandboxBudget(approval.budgetId(),approval.reference(),config.merchantGoId(),owner)
                .isPresent() ? approval : null;
    }

    /** Runs after the durable CREATE insert, in the same account/quote transaction. */
    public void reserve(Approval approval, UUID intent) {
        boolean reserved=config.strictStagingSandbox()
                ?intents.reserveStagingSandboxQuote(approval.budgetId(),approval.reference(),intent)
                :intents.reserveSandboxBudget(approval.budgetId(),approval.reference(),intent);
        if (!reserved) throw denied();
    }

    private static PaymentException denied() {
        return new PaymentException(HttpStatus.CONFLICT,"GOPAY_ADMISSION_DENIED","Native checkout is outside its approved admission scope.");
    }
}
