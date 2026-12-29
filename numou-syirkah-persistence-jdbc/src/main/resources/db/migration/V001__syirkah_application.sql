-- PostgreSQL baseline for atomic Syirkah calculation application.
-- Tenant/company values are opaque identifiers; do not coerce them to UUIDs.
CREATE TABLE syirkah_application (
 application_id varchar(128) PRIMARY KEY, tenant_id varchar(128) NOT NULL, company_id varchar(128) NOT NULL,
 calculation_id varchar(128) NOT NULL, agreement_id varchar(128) NOT NULL,
 agreement_revision integer NOT NULL CHECK (agreement_revision > 0),
 calculation_hash char(64) NOT NULL CHECK (calculation_hash ~ '^[0-9a-f]{64}$'),
 policy_id varchar(128) NOT NULL, policy_version varchar(128) NOT NULL, approval_id varchar(128) NOT NULL,
 applied_by varchar(128) NOT NULL, applied_at timestamptz NOT NULL,
 aggregate_sequence bigint NOT NULL CHECK (aggregate_sequence > 0),
 CONSTRAINT uq_syirkah_application_identity UNIQUE (tenant_id, company_id, agreement_id, calculation_id, calculation_hash),
 CONSTRAINT uq_syirkah_application_sequence UNIQUE (tenant_id, company_id, agreement_id, aggregate_sequence),
 CONSTRAINT uq_syirkah_application_scope UNIQUE (tenant_id, company_id, application_id)
);
CREATE TABLE syirkah_partner_movement (
 movement_id varchar(128) PRIMARY KEY, tenant_id varchar(128) NOT NULL, company_id varchar(128) NOT NULL,
 application_id varchar(128) NOT NULL, agreement_id varchar(128) NOT NULL,
 agreement_revision integer NOT NULL CHECK (agreement_revision > 0), party_id varchar(128) NOT NULL,
 amount numeric(38,9) NOT NULL CHECK (amount >= 0), currency_code char(3) NOT NULL CHECK (currency_code ~ '^[A-Z]{3}$'),
 currency_scale smallint NOT NULL CHECK (currency_scale BETWEEN 0 AND 9),
 allocation_basis varchar(256) NOT NULL, allocation_ratio varchar(128) NOT NULL,
 calculation_hash char(64) NOT NULL CHECK (calculation_hash ~ '^[0-9a-f]{64}$'), occurred_at timestamptz NOT NULL,
 CONSTRAINT fk_syirkah_movement_application FOREIGN KEY (tenant_id, company_id, application_id)
 REFERENCES syirkah_application (tenant_id, company_id, application_id),
 CONSTRAINT uq_syirkah_movement_party UNIQUE (tenant_id, company_id, application_id, party_id)
);
CREATE TABLE syirkah_idempotency (
 tenant_id varchar(128) NOT NULL, company_id varchar(128) NOT NULL, idempotency_key varchar(256) NOT NULL,
 request_fingerprint char(64) NOT NULL CHECK (request_fingerprint ~ '^[0-9a-f]{64}$'),
 application_id varchar(128) NOT NULL, aggregate_sequence bigint NOT NULL CHECK (aggregate_sequence > 0),
 created_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY (tenant_id, company_id, idempotency_key),
 CONSTRAINT fk_syirkah_idempotency_application FOREIGN KEY (tenant_id, company_id, application_id)
 REFERENCES syirkah_application (tenant_id, company_id, application_id)
);
CREATE TABLE syirkah_outbox (
 event_id varchar(128) PRIMARY KEY, tenant_id varchar(128) NOT NULL, company_id varchar(128) NOT NULL,
 aggregate_type varchar(64) NOT NULL, aggregate_id varchar(128) NOT NULL,
 aggregate_sequence bigint NOT NULL CHECK (aggregate_sequence > 0),
 event_type varchar(128) NOT NULL, schema_version integer NOT NULL CHECK (schema_version > 0),
 payload jsonb NOT NULL, occurred_at timestamptz NOT NULL, published_at timestamptz,
 attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0), last_error text,
 CONSTRAINT uq_syirkah_outbox_aggregate_sequence
 UNIQUE (tenant_id, company_id, aggregate_type, aggregate_id, aggregate_sequence)
);
CREATE INDEX ix_syirkah_outbox_unpublished ON syirkah_outbox (occurred_at, event_id) WHERE published_at IS NULL;
CREATE INDEX ix_syirkah_movement_agreement_party ON syirkah_partner_movement (tenant_id, company_id, agreement_id, party_id, occurred_at);
ALTER TABLE syirkah_application ENABLE ROW LEVEL SECURITY;
ALTER TABLE syirkah_partner_movement ENABLE ROW LEVEL SECURITY;
ALTER TABLE syirkah_idempotency ENABLE ROW LEVEL SECURITY;
ALTER TABLE syirkah_outbox ENABLE ROW LEVEL SECURITY;
CREATE POLICY syirkah_application_tenant_scope ON syirkah_application
 USING (tenant_id = current_setting('app.tenant_id', true) AND company_id = current_setting('app.company_id', true))
 WITH CHECK (tenant_id = current_setting('app.tenant_id', true) AND company_id = current_setting('app.company_id', true));
CREATE POLICY syirkah_movement_tenant_scope ON syirkah_partner_movement
 USING (tenant_id = current_setting('app.tenant_id', true) AND company_id = current_setting('app.company_id', true))
 WITH CHECK (tenant_id = current_setting('app.tenant_id', true) AND company_id = current_setting('app.company_id', true));
CREATE POLICY syirkah_idempotency_tenant_scope ON syirkah_idempotency
 USING (tenant_id = current_setting('app.tenant_id', true) AND company_id = current_setting('app.company_id', true))
 WITH CHECK (tenant_id = current_setting('app.tenant_id', true) AND company_id = current_setting('app.company_id', true));
CREATE POLICY syirkah_outbox_tenant_scope ON syirkah_outbox
 USING (tenant_id = current_setting('app.tenant_id', true) AND company_id = current_setting('app.company_id', true))
 WITH CHECK (tenant_id = current_setting('app.tenant_id', true) AND company_id = current_setting('app.company_id', true));
