-- Immutable Governance decision evidence and the current authorization head for each calculation.
CREATE TABLE syirkah_governance_decision_evidence (
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    calculation_id varchar(128) NOT NULL,
    event_id uuid NOT NULL,
    decision_id uuid NOT NULL,
    calculation_hash char(64) NOT NULL CHECK (calculation_hash ~ '^[0-9a-f]{64}$'),
    agreement_id varchar(128) NOT NULL,
    agreement_revision integer NOT NULL CHECK (agreement_revision > 0),
    sharia_policy_id varchar(128) NOT NULL,
    sharia_policy_version varchar(128) NOT NULL,
    evidence_state varchar(24) NOT NULL CHECK (evidence_state IN ('APPROVED', 'REJECTED', 'NON_AUTHORIZING')),
    decided_by varchar(256) NOT NULL,
    decided_at timestamptz NOT NULL,
    decision_revision integer NOT NULL CHECK (decision_revision > 0),
    supersedes_decision_id uuid,
    source_event_hash char(64) NOT NULL CHECK (source_event_hash ~ '^[0-9a-f]{64}$'),
    recorded_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, company_id, calculation_id, decision_id),
    UNIQUE (tenant_id, company_id, event_id),
    UNIQUE (tenant_id, company_id, calculation_id, event_id),
    CHECK (length(trim(calculation_id)) > 0),
    CHECK (length(trim(agreement_id)) > 0),
    CHECK (length(trim(sharia_policy_id)) > 0),
    CHECK (length(trim(sharia_policy_version)) > 0),
    CHECK (length(trim(decided_by)) > 0),
    CHECK (supersedes_decision_id IS NULL OR supersedes_decision_id <> decision_id),
    FOREIGN KEY (tenant_id, company_id, calculation_id, supersedes_decision_id)
        REFERENCES syirkah_governance_decision_evidence
            (tenant_id, company_id, calculation_id, decision_id)
        DEFERRABLE INITIALLY IMMEDIATE
);

CREATE TABLE syirkah_calculation_approval_current (
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    calculation_id varchar(128) NOT NULL,
    current_decision_id uuid NOT NULL,
    evidence_state varchar(24) NOT NULL CHECK (evidence_state IN ('APPROVED', 'REJECTED', 'NON_AUTHORIZING')),
    updated_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, company_id, calculation_id),
    FOREIGN KEY (tenant_id, company_id, calculation_id, current_decision_id)
        REFERENCES syirkah_governance_decision_evidence
            (tenant_id, company_id, calculation_id, decision_id)
);

ALTER TABLE syirkah_governance_decision_evidence ENABLE ROW LEVEL SECURITY;
ALTER TABLE syirkah_calculation_approval_current ENABLE ROW LEVEL SECURITY;

CREATE POLICY syirkah_governance_decision_evidence_tenant_scope
    ON syirkah_governance_decision_evidence
    USING (tenant_id = current_setting('app.tenant_id', true)
       AND company_id = current_setting('app.company_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
            AND company_id = current_setting('app.company_id', true));

CREATE POLICY syirkah_calculation_approval_current_tenant_scope
    ON syirkah_calculation_approval_current
    USING (tenant_id = current_setting('app.tenant_id', true)
       AND company_id = current_setting('app.company_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
            AND company_id = current_setting('app.company_id', true));

CREATE INDEX ix_syirkah_governance_evidence_decision
    ON syirkah_governance_decision_evidence
       (tenant_id, company_id, calculation_id, decided_at, decision_revision);
