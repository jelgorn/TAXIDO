package eu.taxido.backend.dispatch.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(value="taxido.dispatch.geography",ignoreUnknownFields=false)
public record GeographicDiscoverySettings(@DefaultValue("false") boolean zonesEnabled) { }
