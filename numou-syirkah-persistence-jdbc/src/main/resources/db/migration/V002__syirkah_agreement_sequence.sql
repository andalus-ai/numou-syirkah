-- Allocate an agreement sequence under a single-row PostgreSQL upsert.
CREATE TABLE syirkah_agreement_sequence (
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    agreement_id varchar(128) NOT NULL,
    last_sequence bigint NOT NULL CHECK (last_sequence > 0),
    PRIMARY KEY (tenant_id, company_id, agreement_id)
);

-- The application service appends movements before writing the application
-- header. Defer this FK so both writes remain in the same atomic commit.
ALTER TABLE syirkah_partner_movement
    DROP CONSTRAINT fk_syirkah_movement_application;
ALTER TABLE syirkah_partner_movement
    ADD CONSTRAINT fk_syirkah_movement_application
    FOREIGN KEY (tenant_id, company_id, application_id)
    REFERENCES syirkah_application (tenant_id, company_id, application_id)
    DEFERRABLE INITIALLY DEFERRED;

ALTER TABLE syirkah_agreement_sequence ENABLE ROW LEVEL SECURITY;
CREATE POLICY syirkah_agreement_sequence_tenant_scope ON syirkah_agreement_sequence
    USING (tenant_id = current_setting('app.tenant_id', true)
       AND company_id = current_setting('app.company_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
            AND company_id = current_setting('app.company_id', true));
