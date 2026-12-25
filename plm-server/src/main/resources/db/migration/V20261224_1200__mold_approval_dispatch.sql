ALTER TABLE plm_mold_approval_action_outbox
    ADD COLUMN IF NOT EXISTS retry_requested boolean NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS next_attempt_at timestamptz NOT NULL DEFAULT now();

ALTER TABLE plm_mold_approval_notification
    ADD COLUMN IF NOT EXISTS retry_requested boolean NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS next_attempt_at timestamptz NOT NULL DEFAULT now();

CREATE INDEX IF NOT EXISTS ix_plm_mold_approval_action_due
    ON plm_mold_approval_action_outbox(status, next_attempt_at, action_event_id)
    WHERE status IN ('pending','retry','running');

CREATE INDEX IF NOT EXISTS ix_plm_mold_approval_notification_due
    ON plm_mold_approval_notification(status, next_attempt_at, notification_id)
    WHERE status IN ('queued','failed');
