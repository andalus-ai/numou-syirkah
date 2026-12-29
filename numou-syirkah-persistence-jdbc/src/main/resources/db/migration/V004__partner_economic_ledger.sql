-- Durable Syirkah partner economic subledger.
-- Its sequence is intentionally separate from calculation-application sequencing.
CREATE TABLE syirkah_economic_ledger_sequence (
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    agreement_id varchar(128) NOT NULL,
    last_sequence bigint NOT NULL CHECK (last_sequence > 0),
    PRIMARY KEY (tenant_id, company_id, agreement_id)
);

ALTER TABLE syirkah_economic_ledger_sequence ENABLE ROW LEVEL SECURITY;
CREATE POLICY syirkah_economic_ledger_sequence_tenant_scope ON syirkah_economic_ledger_sequence
    USING (tenant_id = current_setting('app.tenant_id', true)
       AND company_id = current_setting('app.company_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
            AND company_id = current_setting('app.company_id', true));
CREATE TABLE syirkah_economic_movement (
    movement_id varchar(128) NOT NULL,
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    agreement_id varchar(128) NOT NULL,
    agreement_revision integer NOT NULL CHECK (agreement_revision > 0),
    party_id varchar(128) NOT NULL,
    movement_type varchar(48) NOT NULL CHECK (movement_type IN (
        'CAPITAL_CONTRIBUTION', 'CAPITAL_RETURN', 'PROFIT_ENTITLEMENT',
        'LOSS_ALLOCATION', 'RETAINED_PROFIT_ALLOCATION',
        'DISTRIBUTION_LIABILITY_RECOGNITION', 'DISTRIBUTION_LIABILITY_SETTLEMENT', 'REVERSAL'
    )),
    reversal_of_movement_id varchar(128),
    amount numeric(38,9) NOT NULL CHECK (amount > 0),
    currency_code char(3) NOT NULL CHECK (currency_code ~ '^[A-Z]{3}$'),
    currency_scale smallint NOT NULL CHECK (currency_scale BETWEEN 0 AND 9),
    source_reference varchar(512) NOT NULL,
    source_content_hash char(64) NOT NULL CHECK (source_content_hash ~ '^[0-9a-f]{64}$'),
    evidence_reference varchar(512) NOT NULL,
    aggregate_sequence bigint NOT NULL CHECK (aggregate_sequence > 0),
    occurred_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, company_id, movement_id),
    CONSTRAINT uq_syirkah_economic_movement_agreement_identity
        UNIQUE (tenant_id, company_id, agreement_id, movement_id),
    CONSTRAINT uq_syirkah_economic_movement_sequence
        UNIQUE (tenant_id, company_id, agreement_id, aggregate_sequence),
    CONSTRAINT fk_syirkah_economic_reversal_target
        FOREIGN KEY (tenant_id, company_id, agreement_id, reversal_of_movement_id)
        REFERENCES syirkah_economic_movement (tenant_id, company_id, agreement_id, movement_id)
        DEFERRABLE INITIALLY IMMEDIATE,
    CONSTRAINT ck_syirkah_economic_reversal_reference
        CHECK ((movement_type = 'REVERSAL') = (reversal_of_movement_id IS NOT NULL))
);

CREATE INDEX ix_syirkah_economic_movement_party
    ON syirkah_economic_movement (tenant_id, company_id, agreement_id, party_id, aggregate_sequence);

CREATE TABLE syirkah_economic_command (
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    idempotency_key varchar(256) NOT NULL,
    request_fingerprint char(64) NOT NULL CHECK (request_fingerprint ~ '^[0-9a-f]{64}$'),
    event_id varchar(128) NOT NULL,
    first_sequence bigint NOT NULL CHECK (first_sequence > 0),
    last_sequence bigint NOT NULL CHECK (last_sequence >= first_sequence),
    created_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, company_id, idempotency_key),
    CONSTRAINT uq_syirkah_economic_command_event UNIQUE (tenant_id, company_id, event_id)
);

ALTER TABLE syirkah_economic_movement ENABLE ROW LEVEL SECURITY;
ALTER TABLE syirkah_economic_command ENABLE ROW LEVEL SECURITY;

CREATE POLICY syirkah_economic_movement_tenant_scope ON syirkah_economic_movement
    USING (tenant_id = current_setting('app.tenant_id', true)
       AND company_id = current_setting('app.company_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
            AND company_id = current_setting('app.company_id', true));

CREATE POLICY syirkah_economic_command_tenant_scope ON syirkah_economic_command
    USING (tenant_id = current_setting('app.tenant_id', true)
       AND company_id = current_setting('app.company_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
            AND company_id = current_setting('app.company_id', true));
