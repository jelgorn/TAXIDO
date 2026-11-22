package eu.taxido.backend.pricing.api;

import eu.taxido.backend.pricing.application.PublicRideOptionsService;
import eu.taxido.backend.pricing.domain.RouteRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PublicRideOptionsController {
    private final PublicRideOptionsService service;
    public PublicRideOptionsController(PublicRideOptionsService service) {this.service=service;}
    @PostMapping(value="/api/v1/public/ride-options",consumes="application/json",produces="application/json")
    PublicRideOptionsService.Result estimate(@RequestAttribute("publicRoute") RouteRequest route) {return service.estimate(route);}
}
