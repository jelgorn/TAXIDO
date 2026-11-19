-- Nullable legacy data remains unknown; no reconstructed identities or addresses.
ALTER TABLE taxido.driver_profile ADD COLUMN display_name varchar(100)
 CHECK (display_name IS NULL OR (display_name=btrim(display_name) AND display_name<>'' AND display_name !~ '[[:cntrl:]]'));
CREATE TABLE taxido.driver_profile_image (
 id uuid PRIMARY KEY, driver_id uuid NOT NULL REFERENCES taxido.driver_profile(id),
 png bytea NOT NULL CHECK (octet_length(png) BETWEEN 1 AND 2097152),
 created_at timestamptz NOT NULL DEFAULT now(), actor_account_id uuid NOT NULL REFERENCES taxido.identity_account(id),
 UNIQUE(id,driver_id)
);
ALTER TABLE taxido.driver_profile ADD COLUMN image_id uuid;
ALTER TABLE taxido.driver_profile ADD FOREIGN KEY(image_id,id) REFERENCES taxido.driver_profile_image(id,driver_id);
ALTER TABLE taxido.vehicle ADD COLUMN color varchar(80)
 CHECK (color IS NULL OR (color=btrim(color) AND color<>'' AND color !~ '[[:cntrl:]]'));
GRANT SELECT,INSERT ON taxido.driver_profile_image TO taxido_app;
GRANT UPDATE(display_name,image_id) ON taxido.driver_profile TO taxido_app;
GRANT UPDATE(color) ON taxido.vehicle TO taxido_app;

CREATE TABLE taxido.pricing_quote_place (
 quote_id uuid NOT NULL REFERENCES taxido.pricing_quote(id), position integer NOT NULL CHECK(position BETWEEN 0 AND 9),
 name varchar(200), formatted_address varchar(500), place_id varchar(300),
 source varchar(16) NOT NULL CHECK(source IN ('PLACES','MAP','GPS','MANUAL','UNKNOWN')),
 verification varchar(24) NOT NULL CHECK(verification='UNVERIFIED'), PRIMARY KEY(quote_id,position),
 CHECK(name IS NULL OR (name=btrim(name) AND name<>'' AND name !~ '[[:cntrl:]]')),
 CHECK(formatted_address IS NULL OR (formatted_address=btrim(formatted_address) AND formatted_address<>'' AND formatted_address !~ '[[:cntrl:]]')),
 CHECK(place_id IS NULL OR (place_id=btrim(place_id) AND place_id<>'' AND place_id !~ '[[:cntrl:]]'))
);
GRANT SELECT,INSERT ON taxido.pricing_quote_place TO taxido_app;
ALTER TABLE taxido.booking_stop ADD COLUMN name varchar(200), ADD COLUMN formatted_address varchar(500),
 ADD COLUMN place_id varchar(300), ADD COLUMN source varchar(16) NOT NULL DEFAULT 'UNKNOWN',
 ADD COLUMN verification varchar(24) NOT NULL DEFAULT 'UNVERIFIED';
ALTER TABLE taxido.booking_stop ADD CHECK(source IN ('PLACES','MAP','GPS','MANUAL','UNKNOWN')),
 ADD CHECK(verification='UNVERIFIED');

CREATE TABLE taxido.dispatch_ride_snapshot (
 reservation_id uuid PRIMARY KEY REFERENCES taxido.dispatch_capacity_reservation(id),
 booking_id uuid NOT NULL REFERENCES taxido.booking(id), driver_id uuid NOT NULL REFERENCES taxido.driver_profile(id),
 vehicle_id uuid NOT NULL REFERENCES taxido.vehicle(id), display_name varchar(100), image_id uuid REFERENCES taxido.driver_profile_image(id),
 brand varchar(100) NOT NULL, model varchar(100) NOT NULL, color varchar(80), registration_number varchar(10) NOT NULL,
 category varchar(16) NOT NULL, UNIQUE(booking_id,reservation_id,driver_id)
);
-- Capture within the existing reservation transaction, including non-HTTP acceptance callers.
CREATE FUNCTION taxido.capture_customer_ride_snapshot() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER
 SET search_path=pg_catalog, taxido, pg_temp AS $$
BEGIN
 INSERT INTO taxido.dispatch_ride_snapshot
 SELECT NEW.id,NEW.booking_id,NEW.driver_id,NEW.vehicle_id,d.display_name,d.image_id,v.brand,v.model,v.color,v.registration_number,v.category
 FROM taxido.driver_profile d CROSS JOIN taxido.vehicle v WHERE d.id=NEW.driver_id AND v.id=NEW.vehicle_id;
 RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION taxido.capture_customer_ride_snapshot() FROM PUBLIC;
CREATE TRIGGER capture_customer_ride_snapshot AFTER INSERT ON taxido.dispatch_capacity_reservation
 FOR EACH ROW EXECUTE FUNCTION taxido.capture_customer_ride_snapshot();
GRANT SELECT ON taxido.dispatch_ride_snapshot TO taxido_app;

CREATE TABLE taxido.booking_driver_rating (
 booking_id uuid PRIMARY KEY, owner_account_id uuid NOT NULL, reservation_id uuid NOT NULL, driver_id uuid NOT NULL,
 stars integer NOT NULL CHECK(stars BETWEEN 1 AND 5), created_at timestamptz NOT NULL,
 FOREIGN KEY(booking_id,owner_account_id) REFERENCES taxido.booking(id,owner_account_id),
 FOREIGN KEY(booking_id,reservation_id,driver_id) REFERENCES taxido.dispatch_ride_snapshot(booking_id,reservation_id,driver_id)
);
CREATE INDEX booking_driver_rating_driver_idx ON taxido.booking_driver_rating(driver_id);
CREATE FUNCTION taxido.check_completed_driver_rating() RETURNS trigger LANGUAGE plpgsql
 SET search_path=pg_catalog, taxido, pg_temp AS $$
BEGIN
 IF NOT EXISTS(SELECT 1 FROM taxido.booking b
 JOIN taxido.booking_transition_audit a ON a.booking_id=b.id AND a.operation='COMPLETE'
 WHERE b.id=NEW.booking_id AND b.status='COMPLETED' AND b.owner_account_id=NEW.owner_account_id
 AND a.actor_driver_id=NEW.driver_id AND a.reservation_id=NEW.reservation_id) THEN
 RAISE EXCEPTION 'Rating requires the completed ride driver' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION taxido.check_completed_driver_rating() FROM PUBLIC;
CREATE TRIGGER check_completed_driver_rating BEFORE INSERT ON taxido.booking_driver_rating
 FOR EACH ROW EXECUTE FUNCTION taxido.check_completed_driver_rating();
GRANT SELECT,INSERT ON taxido.booking_driver_rating TO taxido_app;
