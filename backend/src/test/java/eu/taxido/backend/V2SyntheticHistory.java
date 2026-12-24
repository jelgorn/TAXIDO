package eu.taxido.backend;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Pre-V36 finance fixtures are seeded on their original schema. Discard their obsolete route copies before V62.
 * Real CASH rows cannot pass V62, so bookings seeded while the schema accepted nothing else continue as legacy CARD ones.
 */
final class V2SyntheticHistory {
    private V2SyntheticHistory() { }

    static void prepare(JdbcTemplate db) {
        var transactions=new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.getDataSource()));
        transactions.executeWithoutResult(status->{
            db.execute("ALTER TABLE taxido.booking DISABLE TRIGGER USER");
            db.execute("ALTER TABLE taxido.dispatch_offer DISABLE TRIGGER dispatch_offer_history_guard");
            db.update("UPDATE taxido.pricing_quote SET snapshot_schema_version=2, snapshot=snapshot-'route'");
            db.update("UPDATE taxido.booking SET quote_snapshot_schema_version=2, quote_snapshot=quote_snapshot-'route', "
                    +"payment_method='CARD'");
            db.update("INSERT INTO taxido.legacy_card_booking SELECT booking_id FROM taxido.legacy_cash_booking");
            db.update("UPDATE taxido.booking_creation_idempotency SET response_snapshot_schema_version=2, "
                    +"response_snapshot=response_snapshot || '{\"stops\":[],\"paymentMethod\":\"CARD\"}'");
            db.update("UPDATE taxido.booking_stop SET latitude=NULL, longitude=NULL");
            db.update("UPDATE taxido.dispatch_offer SET route_preview='[]'");
            db.execute("SET CONSTRAINTS ALL IMMEDIATE");
            db.execute("ALTER TABLE taxido.booking ENABLE TRIGGER USER");
            db.execute("ALTER TABLE taxido.dispatch_offer ENABLE TRIGGER dispatch_offer_history_guard");
        });
    }
}
