package eu.taxido.backend.drivers.application;

import eu.taxido.backend.drivers.repository.DriverLocationRepository;

/** Internal SQL composition boundary only. Never add GPS to DriverView or ADMIN discovery DTOs. */
public final class DriverLocationDiscovery {
    private DriverLocationDiscovery() { }
    public static String freshRelationSql() {return DriverLocationRepository.freshRelationSql();}
    public static String currentRelationSql() {return DriverLocationRepository.currentRelationSql();}
    public static String arrivalRelationSql() {return DriverLocationRepository.arrivalRelationSql();}
}
