ALTER TABLE taxido.mobile_device_registration
    ALTER COLUMN driver_id DROP NOT NULL,
    DROP CONSTRAINT mobile_device_registration_application_id_check,
    ADD CONSTRAINT mobile_device_role_scope CHECK (
        (application_id IN ('eu.taxido.mobile','eu.taxido.mobile.debug') AND driver_id IS NOT NULL)
        OR (application_id IN ('eu.taxido.customer','eu.taxido.customer.debug') AND driver_id IS NULL)
    );

ALTER TABLE taxido.push_event
    ALTER COLUMN offer_id DROP NOT NULL,
    ALTER COLUMN driver_id DROP NOT NULL,
    DROP CONSTRAINT push_event_offer_id_key,
    DROP CONSTRAINT push_event_event_type_check,
    ADD COLUMN booking_id uuid,
    ADD COLUMN recipient_account_id uuid,
    ADD COLUMN reservation_id uuid,
    ADD CONSTRAINT push_event_offer_type UNIQUE(offer_id,event_type),
    ADD CONSTRAINT push_event_booking_type UNIQUE(booking_id,event_type),
    ADD FOREIGN KEY(booking_id,recipient_account_id) REFERENCES taxido.booking(id,owner_account_id),
    ADD FOREIGN KEY(reservation_id,booking_id,driver_id) REFERENCES taxido.dispatch_capacity_reservation(id,booking_id,driver_id),
    ADD CONSTRAINT push_event_recipient CHECK (
        (event_type IN ('OFFER_AVAILABLE','OFFER_UNAVAILABLE') AND offer_id IS NOT NULL AND driver_id IS NOT NULL
            AND booking_id IS NULL AND recipient_account_id IS NULL AND reservation_id IS NULL)
        OR (event_type IN ('ASSIGNED','ARRIVED','IN_PROGRESS','COMPLETED','CANCELLED','ABORTED','EXPIRED','CAPTURED','VOIDED')
            AND offer_id IS NULL AND driver_id IS NULL AND booking_id IS NOT NULL AND recipient_account_id IS NOT NULL AND reservation_id IS NULL)
        OR (event_type IN ('DRIVER_RIDE_COMPLETED','DRIVER_RIDE_ABORTED')
            AND offer_id IS NULL AND driver_id IS NOT NULL AND booking_id IS NOT NULL AND recipient_account_id IS NULL AND reservation_id IS NOT NULL)
    );
GRANT INSERT(event_type,booking_id,recipient_account_id,reservation_id) ON taxido.push_event TO taxido_app;
