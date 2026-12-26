package eu.taxido.backend.drivers.api;

import java.io.IOException;
import java.util.concurrent.Semaphore;
import eu.taxido.backend.drivers.application.DriverRegistration;
import eu.taxido.backend.drivers.application.DriverUploadImage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/driver-registration")
class DriverRegistrationController {
    // Bounds the memory held by request bodies; each may take 8 MB before anything about it is known.
    private static final Semaphore UPLOADS = new Semaphore(8);
    private final DriverRegistration registrations;
    DriverRegistrationController(DriverRegistration registrations) { this.registrations = registrations; }

    @PostMapping(value = "/account", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> account(@Valid @RequestBody AccountRequest request, HttpServletRequest http) {
        registrations.createAccount(request.email(), request.password(), request.firstName(), request.lastName(),
                request.phone(), http.getRemoteAddr());
        return ResponseEntity.accepted().build();
    }

    @GetMapping
    ResponseEntity<DriverRegistration.View> view() { return ok(registrations.view()); }

    @PutMapping(value = "/personal", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DriverRegistration.View> personal(@Valid @RequestBody PersonalRequest request) {
        return ok(registrations.personal(request.firstName(), request.lastName(), request.phone()));
    }

    @PutMapping(value = "/vehicle", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DriverRegistration.View> vehicle(@RequestBody VehicleRequest request) {
        return ok(registrations.vehicle(request.brand(), request.model(), request.year(), request.color(),
                request.plate(), request.seats()));
    }

    @PutMapping(value = "/files/{kind}", consumes = {MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE})
    ResponseEntity<DriverRegistration.View> upload(@PathVariable DriverRegistration.Kind kind, HttpServletRequest http) throws IOException {
        // Refuse a declared oversize before reading, and never read more than the limit of an undeclared one.
        if (http.getContentLengthLong() > DriverUploadImage.MAX_UPLOAD_BYTES) throw DriverUploadImage.tooLarge();
        if (!UPLOADS.tryAcquire()) throw DriverUploadImage.busy();
        try {
            byte[] bytes = http.getInputStream().readNBytes(DriverUploadImage.MAX_UPLOAD_BYTES + 1);
            var type = MediaType.parseMediaType(http.getContentType());
            return ok(registrations.upload(kind, bytes, type.getType() + "/" + type.getSubtype()));
        } finally { UPLOADS.release(); }
    }

    @GetMapping("/files/{kind}")
    ResponseEntity<byte[]> file(@PathVariable DriverRegistration.Kind kind) {
        var image = registrations.file(kind);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_TYPE, image.contentType()).body(image.bytes());
    }

    @PostMapping("/complete")
    ResponseEntity<DriverRegistration.View> complete() { return ok(registrations.complete()); }

    private static <T> ResponseEntity<T> ok(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }

    record AccountRequest(@NotBlank @Email @Size(max = 254) @Pattern(regexp = "[\\x21-\\x7E]+") String email,
                          @NotBlank @Size(min = 12, max = 128) String password,
                          String firstName, String lastName, String phone, @AssertTrue boolean acceptedTerms) {
        @Override public String toString() { return "AccountRequest[redacted]"; }
    }
    record PersonalRequest(String firstName, String lastName, String phone, @AssertTrue boolean acceptedTerms) {
        @Override public String toString() { return "PersonalRequest[redacted]"; }
    }
    record VehicleRequest(String brand, String model, Integer year, String color, String plate, Integer seats) {
        @Override public String toString() { return "VehicleRequest[redacted]"; }
    }
}
