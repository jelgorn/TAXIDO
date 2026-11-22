package eu.taxido.backend.drivers.application;

import eu.taxido.backend.drivers.repository.DispatchCandidateReadRepository;

/** Owning-module SQL read contract: category is its single bind parameter.
 * Dispatch composes capacity exclusion before ordering/limiting in one database statement.
 * This relation exposes only driver/vehicle/category/fleet, never credentials or contacts. */
public final class DriverDispatchDiscovery {
    private DriverDispatchDiscovery() { }
    public static String eligibleRelationSql() {return DispatchCandidateReadRepository.eligibleRelationSql();}
}
