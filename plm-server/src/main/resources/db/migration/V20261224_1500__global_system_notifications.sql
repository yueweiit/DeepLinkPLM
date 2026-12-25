CREATE TABLE IF NOT EXISTS plm_system_notification_settings (
    settings_id smallint PRIMARY KEY CHECK (settings_id = 1),
    enabled boolean NOT NULL DEFAULT true,
    system_enabled boolean NOT NULL DEFAULT true,
    robot_private_enabled boolean NOT NULL DEFAULT false,
    robot_group_enabled boolean NOT NULL DEFAULT false,
    robot_code varchar(256),
    robot_client_id varchar(256),
    robot_client_secret_ciphertext text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    updated_by varchar(64)
);

INSERT INTO plm_system_notification_settings(settings_id)
VALUES (1)
ON CONFLICT (settings_id) DO NOTHING;

CREATE TABLE IF NOT EXISTS plm_system_notification_group (
    group_id bigserial PRIMARY KEY,
    group_name varchar(128) NOT NULL,
    enabled boolean NOT NULL DEFAULT true,
    webhook_ciphertext text,
    sign_secret_ciphertext text,
    webhook_fingerprint varchar(64),
    fixed_at_user_ids jsonb NOT NULL DEFAULT '[]'::jsonb,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    updated_by varchar(64),
    deleted_flag integer NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_plm_system_notification_group_webhook
    ON plm_system_notification_group(webhook_fingerprint)
    WHERE webhook_fingerprint IS NOT NULL AND deleted_flag = 0;

CREATE INDEX IF NOT EXISTS ix_plm_system_notification_group_active
    ON plm_system_notification_group(enabled, group_id)
    WHERE deleted_flag = 0;

CREATE TABLE IF NOT EXISTS plm_system_notification_event (
    event_id bigserial PRIMARY KEY,
    module_key varchar(64) NOT NULL,
    source_type varchar(32) NOT NULL DEFAULT '',
    event_code varchar(64) NOT NULL,
    event_name varchar(128) NOT NULL,
    settings_json jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    updated_by varchar(64),
    UNIQUE (module_key, source_type, event_code)
);

CREATE TABLE IF NOT EXISTS plm_system_notification_migration_item (
    migration_key varchar(96) NOT NULL,
    source_type varchar(32) NOT NULL,
    event_code varchar(64) NOT NULL,
    source_fingerprint varchar(64) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (migration_key, source_type, event_code, source_fingerprint)
);

ALTER TABLE plm_mold_approval_notification
    ALTER COLUMN instance_id DROP NOT NULL,
    ADD COLUMN IF NOT EXISTS module_key varchar(64) NOT NULL DEFAULT 'mold_approval',
    ADD COLUMN IF NOT EXISTS source_type varchar(32) NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS sender_version smallint NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS group_id bigint,
    ADD COLUMN IF NOT EXISTS mention_user_ids jsonb NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN IF NOT EXISTS record_kind varchar(16) NOT NULL DEFAULT 'event',
    ADD COLUMN IF NOT EXISTS read_at timestamptz;

CREATE INDEX IF NOT EXISTS ix_plm_notification_inbox
    ON plm_mold_approval_notification(recipient_user_id, notification_id DESC)
    WHERE channel = 'plm';

CREATE INDEX IF NOT EXISTS ix_plm_notification_delivery
    ON plm_mold_approval_notification(status, next_attempt_at, notification_id)
    WHERE channel IN ('dingtalk_personal', 'dingtalk_group') AND record_kind='event';

COMMENT ON TABLE plm_system_notification_settings IS 'PLM 全局通知渠道与钉钉机器人配置';
COMMENT ON TABLE plm_system_notification_group IS 'PLM 全局钉钉群机器人配置，Webhook 与加签密钥加密保存';
COMMENT ON TABLE plm_system_notification_event IS '可扩展的系统通知事件及按事件配置';
