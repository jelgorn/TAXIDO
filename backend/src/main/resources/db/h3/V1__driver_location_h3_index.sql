-- Install only when H3_INDEXED discovery is selected and its benchmark gate has passed.
CREATE INDEX driver_current_location_h3_idx ON taxido.driver_current_location(h3_cell);
