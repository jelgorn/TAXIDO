package eu.taxido.backend.drivers.application;

import java.util.UUID;

/** Eligible operational and capacity snapshot; never authorizes a later command. */
public record DispatchCandidateSnapshot(UUID driverId,UUID vehicleId,String vehicleCategory,UUID fleetId,boolean eligibleSnapshot) { }
