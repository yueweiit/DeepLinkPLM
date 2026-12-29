ALTER TABLE plm_mold_approval_action_outbox
    DROP CONSTRAINT IF EXISTS plm_mold_approval_action_outbox_status_check;

ALTER TABLE plm_mold_approval_action_outbox
    ADD CONSTRAINT plm_mold_approval_action_outbox_status_check
        CHECK (status IN ('pending','running','completed','retry','pending_review','waiting_dependency'));

CREATE TABLE plm_mold_approval_action_dependency (
    dependent_action_event_id bigint NOT NULL
        REFERENCES plm_mold_approval_action_outbox(action_event_id) ON DELETE CASCADE,
    prerequisite_action_event_id bigint NOT NULL
        REFERENCES plm_mold_approval_action_outbox(action_event_id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (dependent_action_event_id, prerequisite_action_event_id),
    CHECK (dependent_action_event_id <> prerequisite_action_event_id)
);

CREATE INDEX ix_plm_mold_action_dependency_prerequisite
    ON plm_mold_approval_action_dependency(prerequisite_action_event_id, dependent_action_event_id);

INSERT INTO plm_mold_approval_action_dependency (
    dependent_action_event_id,
    prerequisite_action_event_id
)
SELECT dependent.action_event_id, prerequisite.action_event_id
  FROM plm_mold_approval_action_outbox dependent
  JOIN plm_mold_approval_action_outbox prerequisite
    ON prerequisite.instance_id = dependent.instance_id
   AND prerequisite.step_no < dependent.step_no
   AND prerequisite.action_code = 'CRM_SKU_SYNC'
 WHERE dependent.action_code = 'CRM_MARK_MOLDED'
ON CONFLICT DO NOTHING;

UPDATE plm_mold_approval_action_outbox dependent
   SET status = 'waiting_dependency',
       last_error = '等待前置 CRM 成品 SKU 同步完成',
       updated_at = now()
 WHERE dependent.status IN ('pending','retry')
   AND EXISTS (
       SELECT 1
         FROM plm_mold_approval_action_dependency dependency
         JOIN plm_mold_approval_action_outbox prerequisite
           ON prerequisite.action_event_id = dependency.prerequisite_action_event_id
        WHERE dependency.dependent_action_event_id = dependent.action_event_id
          AND prerequisite.status <> 'completed'
   );

CREATE INDEX ix_plm_mold_approval_action_waiting_dependency
    ON plm_mold_approval_action_outbox(updated_at, action_event_id)
    WHERE status = 'waiting_dependency';
