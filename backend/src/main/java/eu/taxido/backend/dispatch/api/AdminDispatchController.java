package eu.taxido.backend.dispatch.api;

import java.util.UUID;
import eu.taxido.backend.dispatch.application.AdminDispatchReads;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/dispatch/queue")
class AdminDispatchController {
    private final AdminDispatchReads reads;
    private final eu.taxido.backend.dispatch.application.DispatchService dispatch;
    AdminDispatchController(AdminDispatchReads reads,eu.taxido.backend.dispatch.application.DispatchService dispatch) {this.reads=reads;this.dispatch=dispatch;}
    @PostMapping("/{bookingId}/manual-takeover") ResponseEntity<eu.taxido.backend.dispatch.application.DispatchService.ManualTakeoverReceipt> takeover(@PathVariable UUID bookingId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.manualTakeover(bookingId));
    }
    @GetMapping ResponseEntity<AdminDispatchReads.QueuePage> queue(@RequestParam(required=false) String limit,@RequestParam(required=false) String cursor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reads.queue(limit,cursor));
    }
    @GetMapping("/{bookingId}/candidates") ResponseEntity<AdminDispatchReads.CandidatePage> candidates(@PathVariable UUID bookingId,
            @RequestParam(required=false) String limit,@RequestParam(required=false) String cursor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reads.candidates(bookingId,limit,cursor));
    }
}
