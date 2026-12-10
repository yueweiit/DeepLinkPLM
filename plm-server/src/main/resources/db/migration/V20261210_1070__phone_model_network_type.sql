alter table plm_phone_model_member
  add column if not exists network_type varchar(16);

create index if not exists ix_phone_member_network_type
  on plm_phone_model_member(network_type) where deleted_flag=0;
