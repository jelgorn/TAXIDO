package eu.taxido.backend.customers.api;

import java.net.URI;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import eu.taxido.backend.customers.application.CustomerProfile;
import eu.taxido.backend.customers.application.CustomerService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/customers/me")
class CustomerController {

    private final CustomerService customers;

    CustomerController(CustomerService customers) { this.customers = customers; }

    @GetMapping
    ResponseEntity<CustomerProfile> get(@AuthenticationPrincipal(expression = "accountId()") UUID accountId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(customers.get(accountId));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<CustomerProfile> create(@AuthenticationPrincipal(expression = "accountId()") UUID accountId,
                                           @Valid @RequestBody CreateRequest request) {
        var result = customers.create(accountId, request.firstName(), request.lastName(),
                request.phoneNumber(), request.preferredLanguage());
        var response = result.created() ? ResponseEntity.created(URI.create("/api/v1/customers/me")) : ResponseEntity.ok();
        return response.cacheControl(CacheControl.noStore()).body(result.profile());
    }

    @PatchMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<CustomerProfile> update(@AuthenticationPrincipal(expression = "accountId()") UUID accountId,
                                           @Valid @RequestBody PatchRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(customers.update(accountId,
                request.firstName, request.lastName, request.phoneNumber, request.preferredLanguage));
    }

    record CreateRequest(
            @NotBlank @Size(max = 100) @Pattern(regexp = "[^\\p{Cc}]+") String firstName,
            @NotBlank @Size(max = 100) @Pattern(regexp = "[^\\p{Cc}]+") String lastName,
            @NotBlank @Pattern(regexp = "\\+[1-9][0-9]{6,14}") String phoneNumber,
            @Pattern(regexp = "sk|en") String preferredLanguage) {
        CreateRequest {
            firstName = normalize(firstName);
            lastName = normalize(lastName);
            phoneNumber = normalize(phoneNumber);
            preferredLanguage = preferredLanguage == null ? "en" : preferredLanguage;
        }
        @Override public String toString() { return "CustomerCreateRequest[redacted]"; }
    }

    // Missing properties remain null (unchanged); explicit JSON null is rejected by Jackson.
    static class PatchRequest {
        @Size(min = 1, max = 100) @Pattern(regexp = "[^\\p{Cc}]+")
        private String firstName;
        @Size(min = 1, max = 100) @Pattern(regexp = "[^\\p{Cc}]+")
        private String lastName;
        @Pattern(regexp = "\\+[1-9][0-9]{6,14}")
        private String phoneNumber;
        @Pattern(regexp = "sk|en")
        private String preferredLanguage;

        @JsonSetter(nulls = Nulls.FAIL)
        public void setFirstName(String value) { firstName = normalize(value); }
        @JsonSetter(nulls = Nulls.FAIL)
        public void setLastName(String value) { lastName = normalize(value); }
        @JsonSetter(nulls = Nulls.FAIL)
        public void setPhoneNumber(String value) { phoneNumber = normalize(value); }
        @JsonSetter(nulls = Nulls.FAIL)
        public void setPreferredLanguage(String value) { preferredLanguage = value; }

        @Override public String toString() { return "CustomerPatchRequest[redacted]"; }
    }

    private static String normalize(String value) { return value == null ? null : value.strip(); }
}
