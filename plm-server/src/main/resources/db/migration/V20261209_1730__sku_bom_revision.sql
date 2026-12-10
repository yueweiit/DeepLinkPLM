-- Native BOM rows hold the materials. Only catalog identity and revision ownership are new.
create table plm_sku_bom_revision (
    bom_id bigint primary key references plm_product_bom(product_bom_id),
    route_id bigint not null unique references plm_product_bom_route(product_bom_route_id),
    product_id bigint not null references plm_product(product_id),
    organization_id text not null,
    source_id text not null,
    article text not null,
    route_code text not null,
    base_bom_id bigint not null references plm_product_bom(product_bom_id),
    base_route_id bigint not null references plm_product_bom_route(product_bom_route_id),
    state text not null check (state in ('draft','confirmed','history')),
    revision integer not null default 1,
    request_id uuid not null unique,
    foreign key (route_id,bom_id) references plm_product_bom_route(product_bom_route_id,product_bom_id),
    foreign key (base_route_id,base_bom_id) references plm_product_bom_route(product_bom_route_id,product_bom_id)
);
create unique index uk_sku_bom_current on plm_sku_bom_revision
    (organization_id,source_id,product_id,article,route_code,state) where state in ('draft','confirmed');
