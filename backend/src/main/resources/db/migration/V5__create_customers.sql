CREATE TABLE taxido.customer_profile (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL UNIQUE REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    first_name varchar(100) NOT NULL CHECK (first_name = btrim(first_name) AND first_name <> '' AND first_name !~ '[[:cntrl:]]'),
    last_name varchar(100) NOT NULL CHECK (last_name = btrim(last_name) AND last_name <> '' AND last_name !~ '[[:cntrl:]]'),
    phone_number varchar(16) NOT NULL CHECK (phone_number ~ '^\+[1-9][0-9]{6,14}$'),
    preferred_language varchar(2) NOT NULL DEFAULT 'en' CHECK (preferred_language IN ('sk', 'en')),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL CHECK (updated_at >= created_at)
);

-- Unique account_id already supplies the lookup index. No runtime deletion or identity reassignment.
GRANT SELECT, INSERT ON taxido.customer_profile TO taxido_app;
GRANT UPDATE (first_name, last_name, phone_number, preferred_language, updated_at)
    ON taxido.customer_profile TO taxido_app;
