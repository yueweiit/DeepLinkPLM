package com.yuewei.plm.module.partner;

import java.util.*;
import static com.yuewei.plm.module.partner.PartnerValues.*;

/** Dispatch consumes a local SP position. The original dispatch is settled exactly once, without a local receipt. */
final class CrmSampleTransfers {
    private final PartnerStore store;
    CrmSampleTransfers(PartnerStore store){this.store=store;}

    Map<String,Object> dispatch(String org,String key,Map<String,Object> in) {
        store.access.requirePermission("samples:write");
        String target=CrmSampleService.active(store,org,in.get("department"));
        String site=required(in.get("site"),"目的站点"),day=date(in.get("date"));
        require(Set.of("CN","MX").contains(site),"目的站点无效");
        var items=maps(in.get("items"));require(!items.isEmpty()&&items.size()<=100,"请选择 1 至 100 个批次");
        var transfers=new ArrayList<Long>();
        var identities=items.stream().map(i->number(i.get("identityId"))).distinct().sorted().toList();
        var heads=new HashMap<Long,Map<String,Object>>();
        for(long identity:identities){
            var records=store.jdbc.queryForList("select code,name,data->>'domain' as domain from plm_partner_record where kind='sample_identity' and record_id=? and deleted_flag=0 and status='active' for update",identity);
            require(records.size()==1,"样品主码已变化，请重新选择");
            heads.put(identity,records.get(0));
            store.jdbc.update("update plm_partner_record set data=jsonb_set(data,'{salesManaged}','true') where record_id=?",identity);
        }
        for(var item:items.stream().sorted(Comparator.comparingLong(i->number(i.get("batchId")))).toList()){
            long batchId=number(item.get("batchId")),identity=number(item.get("identityId")),q=qty(item.get("qty"),false);
            var batch=store.load(batchId,"sample",true);
            require(Boolean.TRUE.equals(store.jdbc.queryForObject("""
                select exists(select 1 from plm_partner_record b join plm_partner_record h on h.record_id=b.sample_identity_id
                where b.record_id=? and h.record_id=? and h.status='active' and h.deleted_flag=0)
                """,Boolean.class,batchId,identity)),"批次主码已变化，请重新选择");
            var state=SampleLedger.replay(store.events(batchId));
            var source=maps(state.view().get("positions")).stream().filter(p->text(p.get("positionKey")).equals(item.get("positionKey")))
                .findFirst().orElseThrow(()->invalid("原库存位置已变化"));
            String from=SampleLocations.site(source);
            require(from.equals(site)||from.equals("CN")&&site.equals("MX"),"跨站点只允许中国发往墨西哥");
            require(number(source.get("available"))>=q,"所在库位可用好品不足");
            String tracking=text(in.get("tracking"));if(!site.equals(from))required(tracking,"跨站点物流单号");
            String name="调拨至 "+target;
            long shipment=store.create("sample_shipment",name);
            var cmd=new LinkedHashMap<String,Object>();SampleLocations.fromPosition(source,cmd,"location");
            cmd.putAll(Map.of("date",day,"qty",q,"shipmentId",shipment,"shipmentRowId","1","destination",target));
            var event=SampleLedger.prepare(state,text(batch.get("code")),"dispatch",cmd);
            String eventKey="sales-out-"+shipment;
            store.event(batchId,"dispatch",event,eventKey);
            long eventId=store.jdbc.queryForObject("select event_id from plm_partner_event where record_id=? and request_id=?",Long.class,batchId,eventKey);
            batch.put("balances",SampleLedger.replay(store.events(batchId)).view());store.save(batchId,batch);
            var details=new LinkedHashMap<String,Object>(Map.of("shipmentId",shipment,"dispatchEventId",eventId,"date",day,"tracking",tracking,
                "actorName",store.access.actor().displayName(),"batchCode",batch.get("code"),"fromSite",from));
            var mapped=store.jdbc.queryForList("""
                with products as (
                    select distinct p.product_id from plm_crm_sample_mapping b join plm_product p on p.product_id=b.product_id
                    where b.identity_id=? and b.org=? and p.deleted_flag=0 and p.master_data_status='active'
                      and p.status<>'abandoned' and coalesce(p.lock_status,'') not in ('frozen','abandoned')
                )
                select c.crm_sku_id from plm_crm_catalog_sku c
                where c.crm_sku_id is not null and (c.local_sku_id in (select product_id from products)
                    or c.finished_mapping_id in (
                        select m.mapping_id from plm_finished_product_mapping m
                        join plm_finished_product_mapping_sku x on x.mapping_id=m.mapping_id
                        where m.status='active' and x.product_id in (select product_id from products)))
                union select s.crm_sku_id from plm_crm_listing_sku s join plm_partner_spec p on p.data->>'internalSkuId'=s.internal_sku_id::text
                join plm_sample_identity i on i.basis->>'specId'=p.spec_id::text
                where i.identity_id=? and s.status='synced' and s.crm_sku_id is not null and p.deleted_flag=0
                """,String.class,identity,org,identity);
            if(mapped.size()==1)details.put("sku",mapped.get(0));
            long transfer=store.jdbc.queryForObject("""
                insert into plm_crm_sample_transfer(org,department,identity_id,batch_id,site,qty,remaining,details)
                values(?,?,?,?,?,?,?,?::jsonb) returning id
                """,Long.class,org,in.get("department"),identity,batchId,site,q,q,encode(store.json,details));
            var row=Map.of("rowId","1","sampleIdentityId",identity,"batchId",batchId,"name",batch.get("name"),
                "qty",q,"receivedGood",0,"receivedDamaged",0,"confirmedLoss",0);
            store.save(shipment,Map.of("name",name,"status","dispatched","destination",target,"crmTransferId",transfer,
                "domain",text(heads.get(identity).get("domain")),"origin",from,"direction",site.equals("MX")?"mexico_outbound":"sales_handover","dispatch",details,"rows",List.of(row)));
            store.event(shipment,"sample_shipment_dispatched",event,eventKey);
            transfers.add(transfer);
        }
        return Map.of("transfers",transfers,"department",in.get("department"),"qty",items.stream().mapToLong(i->number(i.get("qty"))).sum(),
            "name",String.join("、",identities.stream().map(i->text(heads.get(i).get("name"))).toList()),
            "sampleCode",String.join("、",identities.stream().map(i->text(heads.get(i).get("code"))).toList()));
    }
    /** A manual match applies only to this dispatch. It does not rewrite the CRM catalogue. */
    Map<String,Object> match(String org,Map<String,Object> in) {
        long transfer=number(in.get("transferId"));
        var rows=store.jdbc.queryForList("""
            select qty,remaining,details::text as facts from plm_crm_sample_transfer
            where id=? and org=? and department=? and identity_id=? and remaining>0 for update
            """,transfer,org,in.get("department"),number(in.get("identityId")));
        require(rows.size()==1,"调拨不存在、归属已变化或已签收");
        var facts=decode(store.json,rows.get(0).get("facts"));
        String previous=text(facts.get("sku"));
        require(previous.equals(text(in.get("previousSku")))&&text(facts.get("seriesId")).equals(text(in.get("previousSeriesId"))),
                "调拨已由其他人匹配，请刷新");
        String sku=required(in.get("sku"),"CRM SKU");
        String series=required(in.get("seriesId"),"CRM 产品系列");
        require(previous.isBlank()||previous.equals(sku)||rows.get(0).get("qty").equals(rows.get(0).get("remaining")),
                "部分签收后不可变更调拨商品");
        facts.put("sku",sku);
        facts.put("seriesId",series);
        facts.put("matchedBy",required(in.get("actorId"),"经办人"));
        store.jdbc.update("update plm_crm_sample_transfer set details=?::jsonb where org=? and id=?",
                encode(store.json,facts),org,transfer);
        return Map.of("transferId",transfer,"sku",sku,"seriesId",series);
    }

    Map<String,Object> accept(String org,String key,Map<String,Object> in) {
        long transfer=number(in.get("transferId"));
        var rows=store.jdbc.queryForList("select *,details::text as facts from plm_crm_sample_transfer where id=? and org=? and department=? and site=? for update",
                transfer,org,in.get("department"),in.get("site"));
        require(rows.size()==1,"调拨不存在或收货部门、站点不符");
        var t=rows.get(0);var facts=decode(store.json,t.get("facts"));long batch=number(t.get("batch_id"));
        String sku=required(facts.get("sku"),"调拨对应的 CRM SKU");
        require(text(in.get("sku")).isEmpty()||sku.equals(in.get("sku")),"调拨 SKU 已变化，请刷新后签收");
        in.put("sku",sku);
        if(!text(facts.get("seriesId")).isBlank()){
            require(text(in.get("seriesId")).isBlank()||facts.get("seriesId").equals(in.get("seriesId")),"调拨产品系列已变化");
            in.put("seriesId",facts.get("seriesId"));
        }
        require(CrmSampleService.actual(in,text(t.get("site"))).toString().compareTo(text(facts.get("date")))>=0,"收货日期早于调拨日期");
        long good=qty(in.get("goodQty"),true),bad=qty(in.get("damaged"),true),loss=qty(in.get("lossQty"),true),total=good+bad+loss;
        long left=number(t.get("remaining"))-total;require(total>0&&left>=0,"本次签收或短少超出在途数");
        if(loss+bad>0)required(in.get("reason"),"短少或损坏原因");
        long shipment=number(facts.get("shipmentId"));
        var shipmentData=locked(shipment,"sample_shipment");var batchData=locked(batch,"sample");
        var row=maps(shipmentData.get("rows")).get(0);
        var ledger=new LinkedHashMap<String,Object>();
        ledger.put("dispatchEventId",facts.get("dispatchEventId"));ledger.put("shipmentId",shipment);
        ledger.put("date",in.get("date"));ledger.put("site",t.get("site"));ledger.put("reason",text(in.get("reason")));
        String eventKey="sales-in-"+UUID.nameUUIDFromBytes((org+":"+key).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var result=new LinkedHashMap<String,Object>();
        if(good+bad>0){
            ledger.put("goodQty",good);ledger.put("damagedQty",bad);ledger.put("qty",good+bad);
            store.event(batch,"crm_receive",ledger,eventKey);
            result.putAll(CrmSampleService.lot(store,org,number(t.get("identity_id")),in,null,transfer,good+bad,bad));
        }
        if(loss>0){ledger.put("qty",loss);store.event(batch,"dispatch_loss",ledger,eventKey+"-loss");}
        row.put("receivedGood",number(row.get("receivedGood"))+good);row.put("receivedDamaged",number(row.get("receivedDamaged"))+bad);
        row.put("confirmedLoss",number(row.get("confirmedLoss"))+loss);
        shipmentData.put("status",left==0?"received":"partially_received");store.save(shipment,shipmentData);
        store.event(shipment,"sample_shipment_receive",in,eventKey);
        batchData.put("balances",SampleLedger.replay(store.events(batch)).view());store.save(batch,batchData);
        store.jdbc.update("update plm_crm_sample_transfer set remaining=? where id=?",left,transfer);
        result.put("qty",good+bad);result.put("transferId",transfer);result.put("remaining",left);return result;
    }
    private Map<String,Object> locked(long id,String kind) {
        var rows=store.jdbc.queryForList("select data::text from plm_partner_record where record_id=? and kind=? and deleted_flag=0 for update",String.class,id,kind);
        require(rows.size()==1,"原调拨记录不可用");return decode(store.json,rows.get(0));
    }
}
