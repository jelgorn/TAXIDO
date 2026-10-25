package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.util.UUID;

public record AbortView(UUID bookingId,String previousStatus,String status,Instant abortedAt,boolean capacityReleased,UUID decisionId) { }
