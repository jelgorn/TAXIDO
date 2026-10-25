-- Supports the composite FK binding the selected profile to the authenticated account.
ALTER TABLE taxido.customer_profile ADD CONSTRAINT customer_profile_id_account_key UNIQUE(id,account_id);
CREATE TABLE taxido.booking (
    id uuid PRIMARY KEY,
    customer_id uuid NOT NULL,
    owner_account_id uuid NOT NULL,
    quote_id uuid NOT NULL UNIQUE REFERENCES taxido.pricing_quote(id) ON DELETE RESTRICT,
    status varchar(24) NOT NULL CHECK (status IN ('WAITING_PAYMENT','SEARCHING','ASSIGNED','ARRIVED','IN_PROGRESS','COMPLETED','CANCELLED','EXPIRED','ABORTED')),
    payment_method varchar(16) NOT NULL CHECK (payment_method='CASH'),
    created_at timestamptz NOT NULL,
    contact_name varchar(201) NOT NULL CHECK (contact_name=btrim(contact_name) AND contact_name<>'' AND contact_name !~ '[[:cntrl:]]'),
    contact_phone varchar(16) NOT NULL CHECK (contact_phone ~ '^\+[1-9][0-9]{6,14}$'),
    tariff_version_id uuid NOT NULL,
    vehicle_category varchar(16) NOT NULL CHECK (vehicle_category IN ('ECONOMY','BUSINESS','FIRST_CLASS','XX7')),
    currency varchar(3) NOT NULL CHECK (currency='EUR'),
    net_total numeric(18,2) NOT NULL CHECK (net_total>=0),
    vat_total numeric(18,2) NOT NULL CHECK (vat_total>=0),
    gross_total numeric(18,2) NOT NULL CHECK (gross_total>0 AND gross_total<10000000000000000 AND gross_total=net_total+vat_total),
    quote_snapshot jsonb NOT NULL CHECK (jsonb_typeof(quote_snapshot)='object'),
    UNIQUE(id,owner_account_id),
    FOREIGN KEY (customer_id,owner_account_id) REFERENCES taxido.customer_profile(id,account_id) ON DELETE RESTRICT,
    CHECK ((quote_snapshot->>'quoteId') IS NOT DISTINCT FROM quote_id::text),
    CHECK ((quote_snapshot->>'ownerAccountId') IS NOT DISTINCT FROM owner_account_id::text),
    CHECK ((quote_snapshot#>>'{tariff,id}') IS NOT DISTINCT FROM tariff_version_id::text),
    CHECK ((quote_snapshot#>>'{tariff,vehicleCategory}') IS NOT DISTINCT FROM vehicle_category),
    CHECK ((quote_snapshot#>>'{tariff,serviceType}') IS NOT DISTINCT FROM 'TAXI'),
    CHECK ((quote_snapshot->>'currency') IS NOT DISTINCT FROM currency),
    CHECK (((quote_snapshot#>>'{breakdown,netTotal}')::numeric) IS NOT DISTINCT FROM net_total),
    CHECK (((quote_snapshot#>>'{breakdown,vatTotal}')::numeric) IS NOT DISTINCT FROM vat_total),
    CHECK (((quote_snapshot#>>'{breakdown,grossTotal}')::numeric) IS NOT DISTINCT FROM gross_total),
    CHECK ((quote_snapshot->>'createdAt') IS NOT NULL AND (quote_snapshot->>'expiresAt') IS NOT NULL
        AND created_at >= (quote_snapshot->>'createdAt')::timestamptz AND created_at < (quote_snapshot->>'expiresAt')::timestamptz)
);
CREATE INDEX booking_owner_created_idx ON taxido.booking(owner_account_id,created_at,id);
CREATE INDEX booking_searching_idx ON taxido.booking(created_at,id) WHERE status='SEARCHING';
CREATE TABLE taxido.booking_stop (
    id uuid PRIMARY KEY,
    booking_id uuid NOT NULL REFERENCES taxido.booking(id) ON DELETE RESTRICT,
    position integer NOT NULL CHECK (position BETWEEN 0 AND 9),
    kind varchar(16) NOT NULL CHECK (kind IN ('PICKUP','VIA','DROPOFF')),
    latitude numeric(10,7) NOT NULL CHECK (latitude BETWEEN -90 AND 90),
    longitude numeric(10,7) NOT NULL CHECK (longitude BETWEEN -180 AND 180),
    UNIQUE(booking_id,position),
    CHECK ((kind='PICKUP' AND position=0) OR (kind<>'PICKUP' AND position>0))
);
CREATE UNIQUE INDEX booking_one_pickup_idx ON taxido.booking_stop(booking_id) WHERE kind='PICKUP';
CREATE UNIQUE INDEX booking_one_dropoff_idx ON taxido.booking_stop(booking_id) WHERE kind='DROPOFF';
CREATE TABLE taxido.booking_transition_audit (
    id uuid PRIMARY KEY,
    booking_id uuid NOT NULL REFERENCES taxido.booking(id) ON DELETE RESTRICT,
    operation varchar(24) NOT NULL CHECK (operation='CREATE'),
    previous_state varchar(24) CHECK (previous_state IS NULL),
    new_state varchar(24) NOT NULL CHECK (new_state='SEARCHING'),
    actor_account_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL,
    UNIQUE(booking_id,operation),
    FOREIGN KEY (booking_id,actor_account_id) REFERENCES taxido.booking(id,owner_account_id) ON DELETE RESTRICT
);
CREATE TABLE taxido.booking_creation_idempotency (
    owner_account_id uuid NOT NULL REFERENCES taxido.customer_profile(account_id) ON DELETE RESTRICT,
    operation varchar(32) NOT NULL CHECK (operation='CREATE_BOOKING_V1'),
    key_hash bytea NOT NULL CHECK (octet_length(key_hash)=32),
    request_hash bytea NOT NULL CHECK (octet_length(request_hash)=32),
    booking_id uuid NOT NULL UNIQUE REFERENCES taxido.booking(id) ON DELETE RESTRICT,
    created_at timestamptz NOT NULL,
    response_snapshot jsonb NOT NULL CHECK (jsonb_typeof(response_snapshot)='object'),
    PRIMARY KEY(owner_account_id,operation,key_hash),
    FOREIGN KEY (booking_id,owner_account_id) REFERENCES taxido.booking(id,owner_account_id) ON DELETE RESTRICT,
    CHECK ((response_snapshot->>'bookingId') IS NOT DISTINCT FROM booking_id::text),
    CHECK ((response_snapshot->>'status') IS NOT DISTINCT FROM 'SEARCHING'),
    CHECK ((response_snapshot->>'paymentMethod') IS NOT DISTINCT FROM 'CASH')
);
GRANT SELECT,INSERT ON taxido.booking,taxido.booking_stop,taxido.booking_transition_audit,
    taxido.booking_creation_idempotency TO taxido_app;
