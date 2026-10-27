package eu.taxido.backend.notifications.application;

import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.notifications.repository.PushRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PushEvents {
    private final PushRepository repository;
    private final PushSettings settings;
    public PushEvents(PushRepository repository,PushSettings settings) {this.repository=repository;this.settings=settings;}
    @Transactional(propagation=Propagation.MANDATORY)
    public void offerCreated(UUID offer,UUID driver,Instant expiresAt) {repository.event(offer,driver,expiresAt,settings.applicationId(),settings.environment());}
}
