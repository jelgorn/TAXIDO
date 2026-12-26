-- XX7 is renamed to XXL everywhere. Only the category code changes: identifiers, prices, totals, commission terms
-- and timestamps stay as they are. V76 belongs to another change.
ALTER TABLE taxido.vehicle DROP CONSTRAINT vehicle_category_check;
ALTER TABLE taxido.pricing_tariff_version DROP CONSTRAINT pricing_tariff_version_vehicle_category_check;
ALTER TABLE taxido.booking DROP CONSTRAINT booking_vehicle_category_check;
ALTER TABLE taxido.dispatch_offer DROP CONSTRAINT dispatch_offer_vehicle_category_check;

-- History is immutable to the application. The migration owner suspends user triggers for this rename only, inside the
-- migration transaction, so no lifecycle guard fires and no realtime or push event is produced.
ALTER TABLE taxido.vehicle DISABLE TRIGGER USER;
ALTER TABLE taxido.pricing_tariff_version DISABLE TRIGGER USER;
ALTER TABLE taxido.booking DISABLE TRIGGER USER;
ALTER TABLE taxido.dispatch_offer DISABLE TRIGGER USER;

UPDATE taxido.vehicle SET category='XXL' WHERE category='XX7';
UPDATE taxido.pricing_tariff_version SET vehicle_category='XXL' WHERE vehicle_category='XX7';
UPDATE taxido.pricing_quote SET snapshot=jsonb_set(snapshot,'{tariff,vehicleCategory}','"XXL"')
    WHERE snapshot#>>'{tariff,vehicleCategory}'='XX7';
UPDATE taxido.booking SET vehicle_category='XXL',
    quote_snapshot=jsonb_set(quote_snapshot,'{tariff,vehicleCategory}','"XXL"') WHERE vehicle_category='XX7';
UPDATE taxido.booking_creation_idempotency
    SET response_snapshot=jsonb_set(response_snapshot,'{price,vehicleCategory}','"XXL"')
    WHERE response_snapshot#>>'{price,vehicleCategory}'='XX7';
UPDATE taxido.dispatch_offer SET vehicle_category='XXL' WHERE vehicle_category='XX7';
UPDATE taxido.dispatch_ride_snapshot SET category='XXL' WHERE category='XX7';

ALTER TABLE taxido.vehicle ENABLE TRIGGER USER;
ALTER TABLE taxido.pricing_tariff_version ENABLE TRIGGER USER;
ALTER TABLE taxido.booking ENABLE TRIGGER USER;
ALTER TABLE taxido.dispatch_offer ENABLE TRIGGER USER;

ALTER TABLE taxido.vehicle ADD CONSTRAINT vehicle_category_check
    CHECK (category IN ('ECONOMY','BUSINESS','FIRST_CLASS','XXL'));
ALTER TABLE taxido.pricing_tariff_version ADD CONSTRAINT pricing_tariff_version_vehicle_category_check
    CHECK (vehicle_category IN ('ECONOMY','BUSINESS','FIRST_CLASS','XXL'));
ALTER TABLE taxido.booking ADD CONSTRAINT booking_vehicle_category_check
    CHECK (vehicle_category IN ('ECONOMY','BUSINESS','FIRST_CLASS','XXL'));
ALTER TABLE taxido.dispatch_offer ADD CONSTRAINT dispatch_offer_vehicle_category_check
    CHECK (vehicle_category IN ('ECONOMY','BUSINESS','FIRST_CLASS','XXL'));
ALTER TABLE taxido.dispatch_ride_snapshot ADD CONSTRAINT dispatch_ride_snapshot_category_check
    CHECK (category IN ('ECONOMY','BUSINESS','FIRST_CLASS','XXL'));
