CREATE TABLE taxido.pricing_tariff_version (
    id uuid PRIMARY KEY,
    version_number bigint NOT NULL CHECK (version_number>0),
    region_code varchar(32) CHECK (region_code ~ '^[A-Z0-9_-]{1,32}$'),
    service_type varchar(16) NOT NULL CHECK (service_type='TAXI'),
    vehicle_category varchar(16) NOT NULL CHECK (vehicle_category IN ('ECONOMY','BUSINESS','FIRST_CLASS','XX7')),
    currency varchar(3) NOT NULL CHECK (currency='EUR'),
    algorithm varchar(32) NOT NULL CHECK (algorithm='LEGACY_KM_MIN_V1'),
    entry_fee_net numeric(12,4) NOT NULL CHECK (entry_fee_net=0),
    fixed_fee_net numeric(12,4) NOT NULL CHECK (fixed_fee_net=0),
    per_minute_net numeric(12,4) NOT NULL CHECK (per_minute_net=0),
    per_km_net numeric(12,4) NOT NULL CHECK (per_km_net>=0 AND per_km_net<100000000),
    outside_per_km_net numeric(12,4) NOT NULL CHECK (outside_per_km_net>=0 AND outside_per_km_net<100000000),
    minimum_net numeric(12,4) NOT NULL CHECK (minimum_net>=0 AND minimum_net<100000000),
    vat_percent numeric(7,4) NOT NULL CHECK (vat_percent BETWEEN 0 AND 100),
    valid_from timestamptz NOT NULL,
    valid_until timestamptz NOT NULL CHECK (valid_until>valid_from),
    status varchar(16) NOT NULL CHECK (status IN ('DRAFT','ACTIVE','RETIRED')),
    created_by uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    created_at timestamptz NOT NULL,
    activated_by uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    activated_at timestamptz,
    retired_by uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    retired_at timestamptz,
    CHECK ((activated_by IS NULL)=(activated_at IS NULL)),
    CHECK ((retired_by IS NULL)=(retired_at IS NULL)),
    CHECK ((status='DRAFT' AND activated_at IS NULL AND retired_at IS NULL)
        OR (status='ACTIVE' AND activated_at IS NOT NULL AND activated_at>=created_at AND retired_at IS NULL)
        OR (status='RETIRED' AND activated_at IS NOT NULL AND retired_at IS NOT NULL AND activated_at>=created_at AND retired_at>=activated_at)),
    CHECK (per_km_net>0 OR minimum_net>0),
    CHECK (outside_per_km_net>0 OR minimum_net>0)
);
CREATE UNIQUE INDEX pricing_tariff_version_scope_idx ON taxido.pricing_tariff_version
    (coalesce(region_code,'*'),service_type,vehicle_category,currency,version_number);
CREATE UNIQUE INDEX pricing_tariff_active_scope_idx ON taxido.pricing_tariff_version
    (coalesce(region_code,'*'),service_type,vehicle_category,currency) WHERE status='ACTIVE';
CREATE TABLE taxido.pricing_quote (
    id uuid PRIMARY KEY,
    owner_account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    tariff_version_id uuid NOT NULL REFERENCES taxido.pricing_tariff_version(id) ON DELETE RESTRICT,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at>created_at),
    currency varchar(3) NOT NULL CHECK (currency='EUR'),
    net_total numeric(18,2) NOT NULL CHECK (net_total>=0),
    vat_total numeric(18,2) NOT NULL CHECK (vat_total>=0),
    gross_total numeric(18,2) NOT NULL CHECK (gross_total>0 AND gross_total<10000000000000000 AND gross_total=net_total+vat_total),
    snapshot jsonb NOT NULL CHECK (jsonb_typeof(snapshot)='object'),
    CHECK ((snapshot->>'quoteId') IS NOT DISTINCT FROM id::text),
    CHECK ((snapshot->>'ownerAccountId') IS NOT DISTINCT FROM owner_account_id::text),
    CHECK ((snapshot#>>'{tariff,id}') IS NOT DISTINCT FROM tariff_version_id::text),
    CHECK ((snapshot->>'currency') IS NOT DISTINCT FROM currency),
    CHECK (((snapshot->>'createdAt')::timestamptz) IS NOT DISTINCT FROM created_at),
    CHECK (((snapshot->>'expiresAt')::timestamptz) IS NOT DISTINCT FROM expires_at),
    CHECK (((snapshot#>>'{breakdown,netTotal}')::numeric) IS NOT DISTINCT FROM net_total),
    CHECK (((snapshot#>>'{breakdown,vatTotal}')::numeric) IS NOT DISTINCT FROM vat_total),
    CHECK (((snapshot#>>'{breakdown,grossTotal}')::numeric) IS NOT DISTINCT FROM gross_total)
);
CREATE INDEX pricing_quote_owner_created_idx ON taxido.pricing_quote(owner_account_id,created_at,id);
GRANT SELECT,INSERT ON taxido.pricing_tariff_version,taxido.pricing_quote TO taxido_app;
GRANT UPDATE(status,activated_by,activated_at,retired_by,retired_at) ON taxido.pricing_tariff_version TO taxido_app;
