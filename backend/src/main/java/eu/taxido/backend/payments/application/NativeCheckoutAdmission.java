package eu.taxido.backend.payments.application;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import eu.taxido.backend.payments.infrastructure.GoPayConfiguration;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** New consent only. Closing/removing the file never stops previously admitted reconciliation. */
@Component
public class NativeCheckoutAdmission {
    private final GoPayConfiguration config;private final PaymentIntentRepository intents;private final ObjectMapper json;private final Clock clock;
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(NativeCheckoutAdmission.class);
    public NativeCheckoutAdmission(GoPayConfiguration config,PaymentIntentRepository intents,ObjectMapper json,Clock clock) {
        this.config=config;this.intents=intents;this.json=json;this.clock=clock;
    }
    private record Approval(Set<UUID> accounts,long maxCents,int maxIntents,Instant opens,Instant closes,String reference) { }
    private Approval read() {
        if(!config.checkoutEnabled() || !"SANDBOX".equals(config.environment()) || config.scenarioAJournal()!=null || config.nativeAdmissionFile()==null)return null;
        try(var input=Files.newInputStream(config.nativeAdmissionFile(),LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes=input.readNBytes(16385);if(bytes.length>16384)return null;
            var root=json.readTree(bytes);
            var keys=Set.of("accounts","maxAmountCents","maxIntentsPerAccount","opensAt","closesAt","approvalReference","operations");
            if(root==null || !root.isObject() || root.size()!=keys.size() || keys.stream().anyMatch(k->!root.has(k)))return null;
            var accounts=root.get("accounts");var operations=root.get("operations");
            if(!accounts.isArray() || accounts.isEmpty() || !operations.isArray() || operations.size()!=3)return null;
            var owners=new HashSet<UUID>();
            for(var account:accounts) {
                if(!account.isString() || !account.asString().matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}") || !owners.add(UUID.fromString(account.asString())))return null;
            }
            var kinds=new HashSet<String>();for(var operation:operations) {if(!operation.isString() || !kinds.add(operation.asString()))return null;}
            // One consent admits its complete hold-safe lifecycle; it never grants REFUND.
            if(!kinds.equals(Set.of("CREATE","CAPTURE","VOID")))return null;
            var cents=root.get("maxAmountCents");var count=root.get("maxIntentsPerAccount");
            if(!cents.isIntegralNumber() || !cents.canConvertToLong() || cents.asLong()<=0 || !count.isIntegralNumber() || !count.canConvertToInt() || count.asInt()<=0)return null;
            if(!root.get("opensAt").isString() || !root.get("closesAt").isString() || !root.get("approvalReference").isString())return null;
            Instant opens=Instant.parse(root.get("opensAt").asString()),closes=Instant.parse(root.get("closesAt").asString());
            String reference=root.get("approvalReference").asString();
            if(!opens.isBefore(closes) || !reference.matches("[A-Za-z0-9_./:-]{8,80}"))return null;
            return new Approval(Set.copyOf(owners),cents.asLong(),count.asInt(),opens,closes,reference+":"+java.util.HexFormat.of().formatHex(GoPayLifecycle.hash(new String(bytes,java.nio.charset.StandardCharsets.UTF_8))));
        } catch(java.io.IOException | RuntimeException invalid) {return null;}
    }
    public boolean available(UUID owner) {
        var approval=read();Instant now=clock.instant();
        return approval!=null && approval.accounts().contains(owner) && !now.isBefore(approval.opens()) && now.isBefore(approval.closes())
                && intents.recent(owner,approval.opens())<approval.maxIntents();
    }
    /** Caller holds the account lock, so concurrent requests cannot overspend its count. */
    public String require(UUID owner,BigDecimal amount,String currency) {
        var approval=read();Instant now=clock.instant();
        if(approval==null || !approval.accounts().contains(owner) || now.isBefore(approval.opens()) || !now.isBefore(approval.closes())
                || !"EUR".equals(currency) || amount.signum()<=0 || amount.movePointRight(2).compareTo(BigDecimal.valueOf(approval.maxCents()))>0
                || intents.recent(owner,approval.opens())>=approval.maxIntents()) {
            log.info("Native checkout admission DENIED; no new consent or provider work accepted");
            throw new PaymentException(HttpStatus.CONFLICT,"GOPAY_ADMISSION_DENIED","Native checkout is outside its approved admission scope.");
        }
        if(intents.unresolvedCheckout(owner)) {
            throw new PaymentException(HttpStatus.CONFLICT,"PAYMENT_RECOVERY_REQUIRED","Resolve the original checkout before starting another.");
        }
        return approval.reference();
    }
}
