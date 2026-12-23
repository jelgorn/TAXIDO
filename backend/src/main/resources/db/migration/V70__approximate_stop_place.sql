-- What the Driver may be told about a finished ride: a street name, never the address it came from.
-- Filled at booking creation and only from text whose origin permits storing it.
ALTER TABLE taxido.booking_stop ADD COLUMN approximate_place varchar(200);

CREATE OR REPLACE VIEW taxido.booking_route_stop AS
    SELECT id,booking_id,position,kind,latitude::numeric AS latitude,longitude::numeric AS longitude,
        name::text AS name,formatted_address::text AS formatted_address,place_id::text AS place_id,
        source::text AS source,verification,approximate_place::text AS approximate_place
    FROM taxido.booking_stop;
