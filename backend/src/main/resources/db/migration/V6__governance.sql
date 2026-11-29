-- Phase 3.5: runtime AI governance.
--   ai_pending_actions: task changes the AI prepared that wait for the user's approval (bulk changes, deletes).
--   ai_audit_events   : append-only record of every agent call, tool call, policy decision and approval.

CREATE TABLE ai_pending_actions (
    id              UUID          PRIMARY KEY,
    owner_id        UUID          NOT NULL,
    conversation_id UUID,
    operation       VARCHAR(20)   NOT NULL,
    summary         VARCHAR(1000) NOT NULL,
    -- JSON list of the prepared task operations, applied exactly as stored when approved.
    payload         TEXT          NOT NULL,
    status          VARCHAR(12)   NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL,
    expires_at      TIMESTAMPTZ   NOT NULL,
    decided_at      TIMESTAMPTZ,
    result          VARCHAR(1000),

    CONSTRAINT chk_ai_pending_actions_operation CHECK (operation IN ('DELETE_TASK', 'BULK_CHANGE')),
    CONSTRAINT chk_ai_pending_actions_status
        CHECK (status IN ('PENDING', 'EXECUTING', 'APPROVED', 'REJECTED', 'EXPIRED', 'FAILED')),
    CONSTRAINT fk_ai_pending_actions_owner FOREIGN KEY (owner_id) REFERENCES app_users (id) ON DELETE CASCADE,
    CONSTRAINT fk_ai_pending_actions_conversation FOREIGN KEY (conversation_id)
        REFERENCES ai_conversations (id) ON DELETE CASCADE
);
CREATE INDEX idx_ai_pending_actions_owner ON ai_pending_actions (owner_id, status);

CREATE TABLE ai_audit_events (
    id              UUID          PRIMARY KEY,
    seq             BIGSERIAL     NOT NULL,
    owner_id        UUID          NOT NULL,
    -- No foreign key: the audit trail outlives a deleted conversation.
    conversation_id UUID,
    request_id      VARCHAR(64),
    type            VARCHAR(20)   NOT NULL,
    name            VARCHAR(80)   NOT NULL,
    outcome         VARCHAR(20)   NOT NULL,
    -- Redacted and truncated (tool arguments, policy details).
    detail          VARCHAR(1000),
    duration_ms     BIGINT,
    tokens          INTEGER,
    created_at      TIMESTAMPTZ   NOT NULL,

    CONSTRAINT chk_ai_audit_events_type
        CHECK (type IN ('REQUEST', 'AGENT', 'TOOL', 'GUARDRAIL', 'BUDGET', 'APPROVAL', 'CHANGE')),
    CONSTRAINT fk_ai_audit_events_owner FOREIGN KEY (owner_id) REFERENCES app_users (id) ON DELETE CASCADE
);
CREATE INDEX idx_ai_audit_events_owner ON ai_audit_events (owner_id, seq DESC);
CREATE INDEX idx_ai_audit_events_conversation ON ai_audit_events (conversation_id, seq);
CREATE INDEX idx_ai_audit_events_created ON ai_audit_events (created_at);
