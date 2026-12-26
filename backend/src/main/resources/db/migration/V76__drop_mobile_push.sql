-- Push notifications are not part of the product. These objects held device routing and delivery
-- attempts only, no booking, payment or audit records. V75 belongs to the GoPay recovery change.
DROP FUNCTION taxido.cleanup_mobile_push();
DROP TABLE taxido.push_delivery;
DROP TABLE taxido.push_event;
DROP TABLE taxido.push_pacing;
DROP TABLE taxido.mobile_device_registration;
-- driver_device_account_key (V26) stays: it duplicates driver_profile_actor_key, and in a restored database
-- the foreign keys to driver_profile(id,account_id) may depend on it.
