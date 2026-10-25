package eu.taxido.backend.infrastructure.metadata;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

// Technical mapping makes Hibernate validate the schema without generating DDL.
@Entity
@Table(name = "application_metadata", schema = "taxido")
class ApplicationMetadata {

    @Id
    @Column(name = "metadata_key", length = 100)
    private String key;

    @Column(name = "metadata_value", length = 255, nullable = false)
    private String value;

    protected ApplicationMetadata() {
    }
}
