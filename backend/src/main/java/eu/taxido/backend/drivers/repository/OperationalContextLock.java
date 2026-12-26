package eu.taxido.backend.drivers.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Short transaction lock serializing DriverVehicleAssignment mutations against Dispatch.
 * Every writer acquires it before account/driver/vehicle row locks. */
@Repository
public class OperationalContextLock {
    private static final long KEY=812442901376L;
    private final JdbcTemplate jdbc;
    OperationalContextLock(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public void exclusive() { jdbc.query("SELECT pg_advisory_xact_lock(?)",(rs,row)->0,KEY); }
    public void shared() { jdbc.query("SELECT pg_advisory_xact_lock_shared(?)",(rs,row)->0,KEY); }
}
