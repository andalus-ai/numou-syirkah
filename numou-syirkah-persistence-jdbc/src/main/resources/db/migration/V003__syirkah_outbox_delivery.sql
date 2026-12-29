-- Durable at-least-once outbox delivery and consumer inbox deduplication.
ALTER TABLE syirkah_outbox
    ADD COLUMN delivery_state varchar(16) NOT NULL DEFAULT 'PENDING'
        CHECK (delivery_state IN ('PENDING', 'IN_FLIGHT', 'PUBLISHED', 'DEAD')),
    ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN attempts_in_cycle integer NOT NULL DEFAULT 0 CHECK (attempts_in_cycle >= 0),
    ADD COLUMN claimed_by varchar(128),
    ADD COLUMN lease_token uuid,
    ADD COLUMN lease_until timestamptz,
    ADD COLUMN dead_lettered_at timestamptz,
    ADD COLUMN delivered_at timestamptz;

UPDATE syirkah_outbox
SET delivery_state = 'PUBLISHED',
    delivered_at = published_at
WHERE published_at IS NOT NULL;

ALTER TABLE syirkah_outbox
    ADD CONSTRAINT ck_syirkah_outbox_lease
    CHECK ((delivery_state = 'IN_FLIGHT') =
           (claimed_by IS NOT NULL AND lease_token IS NOT NULL AND lease_until IS NOT NULL));

CREATE INDEX ix_syirkah_outbox_dispatch
    ON syirkah_outbox (tenant_id, company_id, next_attempt_at, occurred_at, event_id)
    WHERE delivery_state IN ('PENDING', 'IN_FLIGHT');

CREATE INDEX ix_syirkah_outbox_lease_expiry
    ON syirkah_outbox (lease_until)
    WHERE delivery_state = 'IN_FLIGHT';

CREATE TABLE syirkah_inbox (
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    consumer_name varchar(128) NOT NULL,
    event_id varchar(128) NOT NULL,
    received_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, company_id, consumer_name, event_id)
);

ALTER TABLE syirkah_inbox ENABLE ROW LEVEL SECURITY;
CREATE POLICY syirkah_inbox_tenant_scope ON syirkah_inbox
    USING (tenant_id = current_setting('app.tenant_id', true)
       AND company_id = current_setting('app.company_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
            AND company_id = current_setting('app.company_id', true));

ALTER TABLE syirkah_outbox
    ADD CONSTRAINT uq_syirkah_outbox_scope_event UNIQUE (tenant_id, company_id, event_id);

CREATE TABLE syirkah_outbox_replay (
    replay_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id varchar(128) NOT NULL,
    company_id varchar(128) NOT NULL,
    event_id varchar(128) NOT NULL,
    CONSTRAINT fk_syirkah_outbox_replay_event
        FOREIGN KEY (tenant_id, company_id, event_id)
        REFERENCES syirkah_outbox (tenant_id, company_id, event_id),
    replayed_by varchar(128) NOT NULL,
    reason varchar(2000) NOT NULL,
    previous_error text,
    replayed_at timestamptz NOT NULL,
    CONSTRAINT ck_syirkah_outbox_replay_reason CHECK (length(trim(reason)) > 0)
);

ALTER TABLE syirkah_outbox_replay ENABLE ROW LEVEL SECURITY;
CREATE POLICY syirkah_outbox_replay_tenant_scope ON syirkah_outbox_replay
    USING (tenant_id = current_setting('app.tenant_id', true)
       AND company_id = current_setting('app.company_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
            AND company_id = current_setting('app.company_id', true));
