package eu.taxido.backend.earnings.api;

import eu.taxido.backend.earnings.application.EarningsService;
import eu.taxido.backend.earnings.application.EarningsSummary;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/drivers/me/earnings")
class DriverEarningsController {
    private final EarningsService earnings;
    DriverEarningsController(EarningsService earnings) {this.earnings=earnings;}
    @GetMapping("/summary")
    ResponseEntity<EarningsSummary> summary() {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(earnings.summary());}
    @GetMapping
    ResponseEntity<EarningsService.History> history(@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(earnings.history(page,size));
    }
}
