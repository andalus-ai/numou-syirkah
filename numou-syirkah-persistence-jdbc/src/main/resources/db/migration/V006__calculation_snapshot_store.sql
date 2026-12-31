-- Immutable, normalized calculation snapshot persistence.
CREATE TABLE syirkah_calculation_snapshot (
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    calculation_id varchar(128) NOT NULL,
    agreement_id varchar(128) NOT NULL,
    agreement_revision integer NOT NULL CHECK (agreement_revision > 0),
    source_close_id varchar(128) NOT NULL,
    period_start date NOT NULL,
    period_end date NOT NULL CHECK (period_end >= period_start),
    source_cutoff_at timestamptz NOT NULL,
    algorithm_id varchar(128) NOT NULL,
    algorithm_version varchar(128) NOT NULL,
    sharia_policy_id varchar(128) NOT NULL,
    sharia_policy_version varchar(128) NOT NULL,
    currency_code char(3) NOT NULL CHECK (currency_code ~ '^[A-Z]{3}$'),
    currency_scale smallint NOT NULL CHECK (currency_scale BETWEEN 0 AND 9),
    net_result numeric(38,9) NOT NULL,
    result_type varchar(40) NOT NULL CHECK (result_type IN
      ('PROFIT','LOSS','BREAK_EVEN','RESPONSIBILITY_REVIEW_REQUIRED','POLICY_REVIEW_REQUIRED')),
    loss_classification varchar(40) NOT NULL CHECK (loss_classification IN
      ('NONE','ORDINARY_BUSINESS','FORCE_MAJEURE','NEGLIGENCE','MISCONDUCT','DISPUTED')),
    content_hash char(64) NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
    recorded_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, company_id, calculation_id),
    -- Governance subjects carry tenant + calculation ID, not company ID.
    -- Enforce that this reference resolves to exactly one immutable snapshot.
    CONSTRAINT uq_syirkah_calculation_snapshot_tenant_identity UNIQUE (tenant_id, calculation_id),
    CHECK (length(trim(calculation_id)) > 0),
    CHECK (length(trim(agreement_id)) > 0),
    CHECK (length(trim(source_close_id)) > 0),
    CHECK (length(trim(algorithm_id)) > 0),
    CHECK (length(trim(algorithm_version)) > 0),
    CHECK (length(trim(sharia_policy_id)) > 0),
    CHECK (length(trim(sharia_policy_version)) > 0)
);

CREATE TABLE syirkah_calculation_snapshot_allocation (
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    calculation_id varchar(128) NOT NULL,
    party_id varchar(128) NOT NULL,
    amount numeric(38,9) NOT NULL CHECK (amount >= 0),
    allocation_basis varchar(256) NOT NULL,
    allocation_ratio varchar(128) NOT NULL,
    PRIMARY KEY (tenant_id, company_id, calculation_id, party_id),
    FOREIGN KEY (tenant_id, company_id, calculation_id)
      REFERENCES syirkah_calculation_snapshot (tenant_id, company_id, calculation_id)
);

CREATE TABLE syirkah_calculation_snapshot_evidence (
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    calculation_id varchar(128) NOT NULL,
    evidence_ordinal integer NOT NULL CHECK (evidence_ordinal >= 0),
    evidence_ref text NOT NULL CHECK (length(trim(evidence_ref)) > 0),
    PRIMARY KEY (tenant_id, company_id, calculation_id, evidence_ordinal),
    UNIQUE (tenant_id, company_id, calculation_id, evidence_ref),
    FOREIGN KEY (tenant_id, company_id, calculation_id)
      REFERENCES syirkah_calculation_snapshot (tenant_id, company_id, calculation_id)
);

ALTER TABLE syirkah_calculation_snapshot ENABLE ROW LEVEL SECURITY;
ALTER TABLE syirkah_calculation_snapshot_allocation ENABLE ROW LEVEL SECURITY;
ALTER TABLE syirkah_calculation_snapshot_evidence ENABLE ROW LEVEL SECURITY;

CREATE POLICY syirkah_calculation_snapshot_scope ON syirkah_calculation_snapshot
 USING (tenant_id = current_setting('app.tenant_id', true))
 WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
    AND company_id = current_setting('app.company_id', true));
CREATE POLICY syirkah_calculation_snapshot_allocation_scope ON syirkah_calculation_snapshot_allocation
 USING (tenant_id = current_setting('app.tenant_id', true))
 WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
    AND company_id = current_setting('app.company_id', true));
CREATE POLICY syirkah_calculation_snapshot_evidence_scope ON syirkah_calculation_snapshot_evidence
 USING (tenant_id = current_setting('app.tenant_id', true))
 WITH CHECK (tenant_id = current_setting('app.company_id', true)
    AND company_id = current_setting('app.company_id', true));

CREATE INDEX ix_syirkah_calculation_snapshot_agreement
 ON syirkah_calculation_snapshot (tenant_id, company_id, agreement_id, agreement_revision, period_end);

-- Snapshots and their child provenance rows are append-only, including for privileged application roles.
CREATE FUNCTION syirkah_reject_snapshot_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Syirkah calculation snapshots are immutable';
END;
$$;

CREATE TRIGGER trg_syirkah_snapshot_immutable
 BEFORE UPDATE OR DELETE ON syirkah_calculation_snapshot
 FOR EACH ROW EXECUTE FUNCTION syirkah_reject_snapshot_mutation();
CREATE TRIGGER trg_syirkah_snapshot_allocation_immutable
 BEFORE UPDATE OR DELETE ON syirkah_calculation_snapshot_allocation
 FOR EACH ROW EXECUTE FUNCTION syirkah_reject_snapshot_mutation();
CREATE TRIGGER trg_syirkah_snapshot_evidence_immutable
 BEFORE UPDATE OR DELETE ON syirkah_calculation_snapshot_evidence
 FOR EACH ROW EXECUTE FUNCTION syirkah_reject_snapshot_mutation();
