package eu.taxido.backend.fleet.application;

import java.util.List;

public record FleetPage<T>(List<T> items,int page,int size,boolean hasNext) { }
