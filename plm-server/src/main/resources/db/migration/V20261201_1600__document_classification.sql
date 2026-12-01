-- File-library classification is retrieval metadata on the family. Versions and publication snapshots are immutable.
create table plm_document_classification (
    classification_id bigserial primary key,
    family_id bigint not null references plm_attachment(attachment_id),
    usage varchar(32),
    previous_usage varchar(32),
    reversal boolean not null default false,
    actor_id bigint not null references sys_user(user_id),
    changed_at timestamp not null default now()
);
create index ix_document_classification_current on plm_document_classification(family_id, classification_id desc);
create index ix_partner_job_image_attachment on plm_partner_file_job_image(attachment_id) where attachment_id is not null;
