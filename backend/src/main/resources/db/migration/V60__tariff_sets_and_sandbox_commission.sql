-- Existing category tariffs retain their identities and terms during the transition.
ALTER TABLE taxido.pricing_tariff_version ADD COLUMN set_member boolean NOT NULL DEFAULT false;
ALTER TABLE taxido.pricing_tariff_version
    ALTER COLUMN set_member SET DEFAULT true,
    ALTER COLUMN status SET DEFAULT 'DRAFT',
    ADD CONSTRAINT pricing_static_set_terms CHECK (NOT set_member OR (
        per_km_net=outside_per_km_net AND isfinite(valid_from) AND isfinite(valid_until)));

-- Only migration-owned rows can be grandfathered. Runtime inserts always start as new drafts.
REVOKE INSERT ON taxido.pricing_tariff_version FROM taxido_app;
GRANT INSERT(id,version_number,region_code,service_type,vehicle_category,currency,algorithm,
    entry_fee_net,fixed_fee_net,per_minute_net,per_km_net,outside_per_km_net,minimum_net,vat_percent,
    valid_from,valid_until,created_by,created_at) ON taxido.pricing_tariff_version TO taxido_app;

CREATE FUNCTION taxido.guard_tariff_lifecycle() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,taxido AS $$
BEGIN
    IF TG_OP='DELETE' THEN
        IF OLD.status='DRAFT' THEN RETURN OLD; END IF;
    ELSIF OLD.status='DRAFT' AND (NEW.status='DRAFT' OR
        NEW.status='ACTIVE' AND NEW.set_member AND NEW.activated_at>=NEW.valid_from AND NEW.activated_at<NEW.valid_until) THEN
        RETURN NEW;
    ELSIF OLD.status='ACTIVE' AND NEW.status='RETIRED'
        AND (to_jsonb(NEW)-ARRAY['status','retired_by','retired_at'])
            =(to_jsonb(OLD)-ARRAY['status','retired_by','retired_at']) THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'Invalid tariff lifecycle or published tariff mutation' USING ERRCODE='23514';
END $$;
CREATE TRIGGER pricing_tariff_lifecycle BEFORE UPDATE OR DELETE ON taxido.pricing_tariff_version
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_tariff_lifecycle();

-- The existing unique scope/category/version index ensures that four rows mean four distinct categories.
-- Validate the final state so replacement and retirement can update family members in one transaction.
CREATE FUNCTION taxido.check_published_tariff_set() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,taxido AS $$
BEGIN
    IF (SELECT count(*) FROM taxido.pricing_tariff_version anchor
        JOIN taxido.pricing_tariff_version t ON t.set_member AND t.region_code IS NOT DISTINCT FROM anchor.region_code
          AND t.service_type=anchor.service_type AND t.currency=anchor.currency AND t.version_number=anchor.version_number
          AND (t.status,t.valid_from,t.valid_until,t.activated_by,t.activated_at,t.retired_by,t.retired_at)
              IS NOT DISTINCT FROM
              (anchor.status,anchor.valid_from,anchor.valid_until,anchor.activated_by,anchor.activated_at,anchor.retired_by,anchor.retired_at)
        WHERE anchor.id=NEW.id)<>4 THEN
        RAISE EXCEPTION 'Published tariff set requires four matching categories, validity and audit facts' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER pricing_published_set AFTER INSERT OR UPDATE ON taxido.pricing_tariff_version
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.set_member AND NEW.status<>'DRAFT')
    EXECUTE FUNCTION taxido.check_published_tariff_set();
REVOKE ALL ON FUNCTION taxido.guard_tariff_lifecycle(),taxido.check_published_tariff_set() FROM PUBLIC;

CREATE TABLE taxido.sandbox_commission_policy (
    version smallint PRIMARY KEY,
    rate numeric(9,8) NOT NULL,
    basis varchar(16) NOT NULL CHECK(basis='GROSS_TOTAL'),
    rounding varchar(16) NOT NULL CHECK(rounding='HALF_UP'),
    currency varchar(3) NOT NULL CHECK(currency='EUR'),
    payment_method varchar(4) NOT NULL CHECK(payment_method='CARD'),
    environment varchar(7) NOT NULL CHECK(environment='SANDBOX'),
    CHECK((version=1 AND rate=0.10) OR (version=2 AND rate=0.05)),
    UNIQUE(version,rate,basis,rounding,currency,payment_method,environment)
);
INSERT INTO taxido.sandbox_commission_policy VALUES
    (1,0.10,'GROSS_TOTAL','HALF_UP','EUR','CARD','SANDBOX'),
    (2,0.05,'GROSS_TOTAL','HALF_UP','EUR','CARD','SANDBOX');
CREATE TRIGGER sandbox_commission_policy_immutable BEFORE UPDATE OR DELETE ON taxido.sandbox_commission_policy
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_earning_history();
REVOKE ALL ON taxido.sandbox_commission_policy FROM PUBLIC,taxido_app;
GRANT SELECT ON taxido.sandbox_commission_policy TO taxido_app;

ALTER TABLE taxido.sandbox_earning_terms
    DROP CONSTRAINT sandbox_earning_terms_policy_version_check,
    DROP CONSTRAINT sandbox_earning_terms_commission_rate_check,
    ADD CONSTRAINT sandbox_terms_commission_policy_fk
        FOREIGN KEY(policy_version,commission_rate,commission_basis,rounding,currency,payment_method,environment)
        REFERENCES taxido.sandbox_commission_policy(version,rate,basis,rounding,currency,payment_method,environment)
        ON DELETE RESTRICT;
