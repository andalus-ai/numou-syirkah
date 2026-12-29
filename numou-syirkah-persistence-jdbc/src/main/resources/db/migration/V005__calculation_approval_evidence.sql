-- Immutable approval evidence projection and append-only revocation evidence.
-- Governance remains the authority; this local projection is read under lock
-- by the atomic calculation-to-ledger materialization transaction.
CREATE TABLE syirkah_calculation_approval_evidence (
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    approval_id varchar(128) NOT NULL,
    calculation_id varchar(128) NOT NULL,
    calculation_hash char(64) NOT NULL CHECK (calculation_hash ~ '^[0-9a-f]{64}$'),
    agreement_id varchar(128) NOT NULL,
    agreement_revision integer NOT NULL CHECK (agreement_revision > 0),
    policy_id varchar(128) NOT NULL,
    policy_version varchar(128) NOT NULL,
    approved_by varchar(128) NOT NULL,
    approved_at timestamptz NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, company_id, approval_id),
    UNIQUE (tenant_id, company_id, calculation_id, approval_id)
);

CREATE TABLE syirkah_calculation_approval_revocation (
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    approval_id varchar(128) NOT NULL,
    revocation_id varchar(128) NOT NULL,
    revoked_by varchar(128) NOT NULL,
    revoked_at timestamptz NOT NULL,
    reason varchar(1024) NOT NULL,
    PRIMARY KEY (tenant_id, company_id, revocation_id),
    UNIQUE (tenant_id, company_id, approval_id),
    FOREIGN KEY (tenant_id, company_id, approval_id)
        REFERENCES syirkah_calculation_approval_evidence (tenant_id, company_id, approval_id)
);

ALTER TABLE syirkah_calculation_approval_evidence ENABLE ROW LEVEL SECURITY;
ALTER TABLE syirkah_calculation_approval_revocation ENABLE ROW LEVEL SECURITY;

CREATE POLICY syirkah_calculation_approval_evidence_scope ON syirkah_calculation_approval_evidence
    USING (tenant_id = current_setting('app.tenant_id', true)
       AND company_id = current_setting('app.company_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
            AND company_id = current_setting('app.company_id', true));

CREATE POLICY syirkah_calculation_approval_revocation_scope ON syirkah_calculation_approval_revocation
    USING (tenant_id = current_setting('app.tenant_id', true)
       AND company_id = current_setting('app.company_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
            AND company_id = current_setting('app.company_id', true));

CREATE INDEX ix_syirkah_approval_evidence_calculation
    ON syirkah_calculation_approval_evidence
       (tenant_id, company_id, calculation_id, agreement_id, agreement_revision);
