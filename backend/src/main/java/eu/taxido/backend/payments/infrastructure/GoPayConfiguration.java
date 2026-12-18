package eu.taxido.backend.payments.infrastructure;

import java.net.URI;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/** API v3 only. Credentials are selected by deployment configuration, never by an HTTP request. */
@Component
public class GoPayConfiguration {
    public enum Mode {
        SANDBOX("https://gw.sandbox.gopay.com/api", "gw.sandbox.gopay.com"),
        PRODUCTION("https://gate.gopay.cz/api", "gate.gopay.cz");
        final String baseUrl;final String checkoutHost;
        Mode(String baseUrl,String checkoutHost) {this.baseUrl=baseUrl;this.checkoutHost=checkoutHost;}
    }
    final boolean enabled;
    private final boolean checkoutEnabled;
    private final UUID approvedQuoteId;
    private final Path scenarioAJournal;
    private final Path nativeAdmissionFile;
    private final boolean staging;
    private final boolean localSandboxCheckout;
    final Mode mode;
    final String goid,clientId,clientSecret;
    final URI returnUrl,notificationUrl;

    public GoPayConfiguration(Environment environment) {
        enabled=environment.getProperty("taxido.payments.gopay.enabled",Boolean.class,false);
        mode=Mode.valueOf(environment.getProperty("taxido.payments.gopay.environment","SANDBOX"));
        checkoutEnabled=environment.getProperty("taxido.payments.gopay.checkout-enabled",Boolean.class,false);
        String quote=environment.getProperty("taxido.payments.gopay.approved-quote-id","");
        if(!quote.isEmpty() && (mode!=Mode.SANDBOX || !quote.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")))throw invalid();
        approvedQuoteId=quote.isEmpty()?null:UUID.fromString(quote);
        String journal=environment.getProperty("taxido.payments.gopay.scenario-a-journal","");
        String scenarioB=environment.getProperty("taxido.payments.gopay.scenario-b-journal","");
        if(!journal.isEmpty() && !scenarioB.isEmpty())throw invalid();
        if(!scenarioB.isEmpty())journal=scenarioB;
        scenarioAJournal=journal.isEmpty()?null:Path.of(journal);
        if(scenarioAJournal!=null && (!checkoutEnabled || approvedQuoteId!=null || !scenarioAJournal.isAbsolute()
                || !scenarioAJournal.equals(scenarioAJournal.normalize()) || !Path.of(scenarioB.isEmpty()?"scenario-a-intent.json":"scenario-b-intent.json").equals(scenarioAJournal.getFileName())))throw invalid();
        String admission=environment.getProperty("taxido.payments.gopay.native-admission-file","");
        nativeAdmissionFile=admission.isEmpty()?null:Path.of(admission);
        if(nativeAdmissionFile!=null && (!checkoutEnabled || mode!=Mode.SANDBOX || scenarioAJournal!=null || approvedQuoteId!=null
                || !nativeAdmissionFile.isAbsolute() || !nativeAdmissionFile.equals(nativeAdmissionFile.normalize())
                || !Path.of("native-admission.json").equals(nativeAdmissionFile.getFileName())))throw invalid();

        var profiles=Arrays.asList(environment.getActiveProfiles());
        localSandboxCheckout=checkoutEnabled && mode==Mode.SANDBOX && profiles.equals(java.util.List.of("local"))
                && "127.0.0.1".equals(environment.getProperty("server.address"))
                && approvedQuoteId==null && scenarioAJournal==null && nativeAdmissionFile==null;
        staging=environment.acceptsProfiles(Profiles.of("staging"));
        String stagingReference=environment.getProperty("taxido.payments.gopay.staging-approval-reference", "");
        String stagingMerchant=environment.getProperty("taxido.payments.gopay.staging-approved-goid", "");
        boolean worker=environment.getProperty("taxido.payments.gopay.worker-enabled",Boolean.class,false);
        if(checkoutEnabled && (!enabled || !worker || mode!=Mode.SANDBOX || (!localSandboxCheckout
                && !environment.getProperty("taxido.payments.gopay.verification-reference","").matches("[A-Za-z0-9_./:-]{8,150}"))))throw invalid();
        if(staging && (!profiles.equals(java.util.List.of("staging")) || mode!=Mode.SANDBOX
                || approvedQuoteId!=null || scenarioAJournal!=null || checkoutEnabled!=(nativeAdmissionFile!=null)
                || enabled!=worker || environment.getProperty("taxido.payments.gopay.production-approved",Boolean.class,false)))throw invalid();
        if((!staging || !enabled) && (!stagingReference.isEmpty() || !stagingMerchant.isEmpty()))throw invalid();
        if(!enabled) {goid=null;clientId=null;clientSecret=null;returnUrl=null;notificationUrl=null;return;}
        if(!environment.getProperty("taxido.payments.gopay.v3-preauthorization-confirmed",Boolean.class,false))throw invalid();
        boolean production=profiles.contains("prod") || profiles.contains("production");
        if(mode==Mode.PRODUCTION && (!production || profiles.stream().anyMatch(p->!p.equals("prod") && !p.equals("production"))
                || !environment.getProperty("taxido.payments.gopay.production-approved",Boolean.class,false))
                || mode==Mode.SANDBOX && production)throw invalid();
        String prefix="taxido.payments.gopay."+mode.name().toLowerCase(java.util.Locale.ROOT)+".";
        goid=required(environment,prefix+"goid");
        clientId=required(environment,prefix+"client-id");
        clientSecret=required(environment,prefix+"client-secret");
        if(!goid.matches("[1-9][0-9]{0,17}") || clientId.contains(":"))throw invalid();
        if(staging && (!goid.equals(stagingMerchant) || !stagingReference.matches("[A-Za-z0-9_./:-]{8,80}")
                || java.util.stream.Stream.of("goid","client-id","client-secret")
                    .anyMatch(name->!environment.getProperty("taxido.payments.gopay.production."+name, "").isEmpty())))throw invalid();
        if(mode==Mode.PRODUCTION && (clientId.equals(environment.getProperty("taxido.payments.gopay.sandbox.client-id"))
                || clientSecret.equals(environment.getProperty("taxido.payments.gopay.sandbox.client-secret"))))throw invalid();
        returnUrl=publicHttps(required(environment,"taxido.payments.gopay.return-url"));
        notificationUrl=publicHttps(required(environment,"taxido.payments.gopay.notification-url"));
    }
    public boolean enabled() {return enabled;}
    public boolean checkoutEnabled() {return checkoutEnabled;}
    public UUID approvedQuoteId() {return approvedQuoteId;}
    public Path scenarioAJournal() {return scenarioAJournal;}
    public Path nativeAdmissionFile() {return nativeAdmissionFile;}
    public boolean localSandboxCheckout() {return localSandboxCheckout;}
    public boolean strictStagingSandbox() {return staging;}
    public String environment() {return mode.name();}
    public long merchantGoId() {if(!enabled)throw invalid();return Long.parseLong(goid);}
    private static String required(Environment env,String key) {
        String value=env.getProperty(key);
        if(value==null || value.isBlank() || value.chars().anyMatch(Character::isISOControl))throw invalid();
        return value;
    }
    static URI publicHttps(String value) {
        try {
            URI uri=URI.create(value);String host=uri.getHost();
            if(!"https".equals(uri.getScheme()) || host==null || !host.matches("(?i)[a-z0-9-]+(?:\\.[a-z0-9-]+)+")
                    || host.matches("[0-9.]+") || host.endsWith(".localhost") || host.endsWith(".local")
                    || uri.getRawUserInfo()!=null || uri.getFragment()!=null || uri.getRawQuery()!=null
                    || uri.getPort()!=-1 && uri.getPort()!=443)throw invalid();
            return uri;
        } catch(IllegalArgumentException invalid) {throw invalid();}
    }
    URI checkout(String value) {
        try {
            URI uri=URI.create(value);
            if(!"https".equals(uri.getScheme()) || !mode.checkoutHost.equals(uri.getHost()) || uri.getRawUserInfo()!=null
                    || uri.getFragment()!=null || uri.getPort()!=-1 && uri.getPort()!=443)throw invalid();
            return uri;
        } catch(IllegalArgumentException invalid) {throw invalid();}
    }
    static IllegalArgumentException invalid() {return new IllegalArgumentException("GoPay v3 configuration or response is invalid; values redacted.");}
    @Override public String toString() {return "GoPayConfiguration[redacted]";}
}
