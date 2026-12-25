ALTER TABLE plm_mold_approval_action_outbox
    ADD COLUMN IF NOT EXISTS retry_requested boolean NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS next_attempt_at timestamptz NOT NULL DEFAULT now();

ALTER TABLE plm_mold_approval_notification
    ADD COLUMN IF NOT EXISTS retry_requested boolean NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS next_attempt_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN IF NOT EXISTS dedupe_key varchar(256);

ALTER TABLE plm_mold_approval_notification
    DROP CONSTRAINT IF EXISTS plm_mold_approval_notification_status_check;

ALTER TABLE plm_mold_approval_notification
    ADD CONSTRAINT plm_mold_approval_notification_status_check
        CHECK (status IN ('queued','running','sent','failed','pending_review','disabled'));

CREATE UNIQUE INDEX IF NOT EXISTS uk_plm_mold_approval_notification_dedupe
    ON plm_mold_approval_notification(dedupe_key) WHERE dedupe_key IS NOT NULL;

CREATE INDEX IF NOT EXISTS ix_plm_mold_approval_action_due
    ON plm_mold_approval_action_outbox(status, next_attempt_at, action_event_id)
    WHERE status IN ('pending','retry','running');

CREATE INDEX IF NOT EXISTS ix_plm_mold_approval_notification_due
    ON plm_mold_approval_notification(status, next_attempt_at, notification_id)
    WHERE status IN ('queued','running','failed');

UPDATE plm_research_flow_template
   SET nodes = '[
     {"stepNo":1,"nodeCode":"INIT_3D","name":"立项与画3D产品图","nodeType":"SYSTEM","systemAction":"INITIATIVE_3D","legacyStages":[1,2],"description":"完成产品立项和3D产品图确认","ownerUserId":null,"requiredMaterials":["立项资料","3D产品图"]},
     {"stepNo":2,"nodeCode":"PRINT_SAMPLE","name":"3D打印与样品确认","nodeType":"SYSTEM","systemAction":"PRINT_SAMPLE","legacyStages":[3,4],"description":"完成3D打印和样品确认","ownerUserId":null,"requiredMaterials":["3D打印件","样品确认记录"]},
     {"stepNo":3,"nodeCode":"MOLD_DESIGN","name":"模具设计与开模","nodeType":"SYSTEM","systemAction":"MOLD_DESIGN","legacyStages":[5,6],"description":"完成模具设计和开模","ownerUserId":null,"requiredMaterials":["模具设计资料","开模申请"]},
     {"stepNo":4,"nodeCode":"PILOT","name":"试产","nodeType":"SYSTEM","systemAction":"PILOT","legacyStages":[7],"description":"完成试产和验证","ownerUserId":null,"requiredMaterials":["试产记录"]},
     {"stepNo":5,"nodeCode":"MOLD_TRANSFER","name":"发模","nodeType":"SYSTEM","systemAction":"MOLD_TRANSFER","legacyStages":[8],"description":"完成模具发运和交接","ownerUserId":null,"requiredMaterials":["发运资料"]}
   ]'::jsonb
 WHERE template_name='新品研发五阶段标准流程' AND version_no=1 AND deleted_flag=0
   AND NOT (nodes @> '[{"nodeCode":"INIT_3D","legacyStages":[1,2]}]'::jsonb);
