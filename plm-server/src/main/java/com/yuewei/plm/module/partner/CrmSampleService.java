package com.yuewei.plm.module.partner;

import com.yuewei.plm.module.integration.crm.openapi.CrmApiException;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.yuewei.plm.module.partner.PartnerValues.*;

@Service @RequiredArgsConstructor
public class CrmSampleService {
    private final PartnerStore store;

    public Map<String,Object> resolve(String org,Map<String,Object> in) {
        var choices=new CrmSampleSources(store).candidates(org,in);
        return Map.of("items",choices,"requiresReview",choices.size()!=1);
    }
    public Map<String,Object> operation(String org,String key) {
        var rows=store.jdbc.queryForList("select result::text from plm_crm_sample_operation where org=? and request_id=?",String.class,org,key);
        return rows.isEmpty()?Map.of("found",false):Map.of("found",true,"result",decode(store.json,rows.get(0)));
    }

    @Transactional
    public Map<String,Object> write(String org,String key,String action,Map<String,Object> body) {
        require(key!=null&&key.matches("[A-Za-z0-9_-]{8,80}"),"请提供有效的 Idempotency-Key");
        String digest=PartnerQualityRules.digest(store.json,Map.of("action",action,"body",body));
        // Serialize commit order for the change cursor as well as retries and receipts against the same order line.
        store.jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))","crm-samples:"+org);
        var prior=store.jdbc.queryForList("select digest,result::text from plm_crm_sample_operation where org=? and request_id=?",org,key);
        if(!prior.isEmpty()){
            var previous=decode(store.json,prior.get(0).get("result"));
            // Closing an unknown receipt and committing it share the same lock and request ID.
            if(action.equals("withdraw-receipt")&&Set.of("receipts","withdraw-receipt").contains(text(previous.get("action"))))
                return previous;
            if(!digest.equals(prior.get(0).get("digest")))throw new CrmApiException(409,"IDEMPOTENCY_CONFLICT","提交编号已用于其他内容");
            return decode(store.json,prior.get(0).get("result"));
        }
        if(!action.equals("departments"))required(body.get("actorId"),"经办人");
        body=new LinkedHashMap<>(body);
        body.put("requestId",key);
        var result=new LinkedHashMap<String,Object>();
        result.put("requestId",key);result.put("action",action);
        result.putAll(switch(action) {
            case "departments" -> sync(org,body);
            case "customer" -> Map.of("plmCustomerId",new CrmSampleSources(store).customer(org,body));
            case "receipts" -> receipt(org,body);
            case "withdraw-receipt" -> Map.of("withdrawn",true);
            case "match-transfer" -> new CrmSampleTransfers(store).match(org,body);
            case "loans" -> lend(org,body);
            case "returns","losses" -> settle(org,body,action.equals("losses"));
            case "corrections","reassign" -> correct(org,body,action.equals("reassign"));
            case "dispatch" -> new CrmSampleTransfers(store).dispatch(org,key,body);
            case "receive" -> new CrmSampleTransfers(store).accept(org,key,body);
            default -> throw invalid("样品业务无效");
        });
        store.jdbc.update("insert into plm_crm_sample_operation(org,request_id,action,digest,body,result) values(?,?,?,?,?::jsonb,?::jsonb)",
                org,key,action,digest,encode(store.json,body),encode(store.json,result));
        return result;
    }
    private Map<String,Object> sync(String org,Map<String,Object> body) {
        var items=maps(body.get("items"));
        require(items.size()<=500,"请分批同步部门");
        for(var item:items){
            require(item.get("active") instanceof Boolean,"请提供部门状态");
            store.jdbc.update("""
                insert into plm_crm_sample_department(org,department,name,parent_id,active) values(?,?,?,?,?)
                on conflict(org,department) do update set name=excluded.name,parent_id=excluded.parent_id,active=excluded.active
                """,org,required(item.get("id"),"部门编号"),required(item.get("name"),"部门名称"),text(item.get("parentId")),item.get("active"));
        }
        return Map.of("count",items.size());
    }
    static String active(PartnerStore store,String org,Object id) {
        var rows=store.jdbc.queryForList("select name from plm_crm_sample_department where org=? and department=? and active for share",String.class,org,required(id,"部门"));
        require(rows.size()==1,"部门已停用或未同步");return rows.get(0);
    }
    static LocalDate actual(Map<String,Object> in,String site) {
        require(Set.of("CN","MX").contains(site),"站点无效");
        try {
            LocalDate day=LocalDate.parse(text(in.get("date")));
            require(!day.isAfter(LocalDate.now(ZoneId.of(site.equals("MX")?"America/Mexico_City":"Asia/Shanghai"))),"实际日期不能晚于当地今天");
            return day;
        } catch(java.time.format.DateTimeParseException e){throw invalid("请填写实际日期");}
    }
    private Map<String,Object> receipt(String org,Map<String,Object> in) {
        active(store,org,in.get("department"));actual(in,text(in.get("site")));
        String line=required(in.get("lineId"),"订单行");required(in.get("orderId"),"订单");
        long q=qty(in.get("qty"),false),shipped=qty(in.get("shipped"),false);
        long used=store.jdbc.queryForObject("select coalesce(sum(received),0) from plm_crm_sample_lot where org=? and line_id=?",Long.class,org,line);
        require(used+q<=shipped,"收样总量超过订单行实际已发货量");
        long identity=new CrmSampleSources(store).identity(org,in);
        return lot(store,org,identity,in,line,null,q,0);
    }
    static Map<String,Object> lot(PartnerStore store,String org,long identity,Map<String,Object> in,String line,Long transfer,long total,long damaged) {
        require(store.jdbc.update("""
            update plm_partner_record set data=jsonb_set(data,'{salesManaged}','true'),updated_at=now()
              where record_id=? and kind='sample_identity' and deleted_flag=0 and status='active' and not jsonb_exists(data,'redirectIdentityId')
            """,identity)==1,"样品主码不可用，请先核对身份");
        long lot=store.jdbc.queryForObject("""
            insert into plm_crm_sample_lot(org,department,identity_id,site,bin,custodian,line_id,transfer_id,details,received,available,damaged)
            values(?,?,?,?,?,?,?,?,?::jsonb,?,?,?) returning id
            """,Long.class,org,in.get("department"),identity,in.get("site"),required(in.get("bin"),"库位"),required(in.get("custodian"),"保管人"),
                line,transfer,encode(store.json,in),total,total-damaged,damaged);
        return Map.of("lotId",lot,"identityId",identity,"received",total,"department",in.get("department"));
    }
    private Map<String,Object> lock(String org,Map<String,Object> in) {
        var rows=store.jdbc.queryForList("select *,details::text as facts from plm_crm_sample_lot where org=? and id=? and department=? for update",
            org,number(in.get("lotId")),required(in.get("department"),"归属部门"));
        require(rows.size()==1,"样品批次或归属部门已变化");
        var row=rows.get(0);require(row.get("site").equals(in.get("site")),"不能跨站点办理借还");
        var day=actual(in,text(row.get("site")));
        require(!day.isBefore(LocalDate.parse(text(decode(store.json,row.get("facts")).get("date")))),"办理日期早于收样日期");
        return row;
    }
    private Map<String,Object> lend(String org,Map<String,Object> in) {
        var row=lock(org,in);long q=qty(in.get("qty"),false);
        require(q<=number(row.get("available")),"可借好品不足，请刷新库存");
        active(store,org,row.get("department"));active(store,org,in.get("borrowerDept"));confirm(in);
        Long customer=null;
        if(!text(in.get("customerId")).isEmpty())customer=new CrmSampleSources(store).customer(org,in);
        else required(in.get("person"),"借用人");
        LocalDate due;
        try{due=LocalDate.parse(text(in.get("due")));}catch(Exception e){throw invalid("请填写有效预计归还日");}
        require(!due.isBefore(LocalDate.parse(text(in.get("date")))),"预计归还不能早于借出日期");
        long id=store.jdbc.queryForObject("""
            insert into plm_crm_sample_loan(lot_id,borrower_dept,customer_id,external_customer,qty,outstanding,due,details)
            values(?,?,?,?,?,?,?,?::jsonb) returning id
            """,Long.class,row.get("id"),in.get("borrowerDept"),customer,in.get("customerId"),q,q,due,encode(store.json,in));
        store.jdbc.update("update plm_crm_sample_lot set available=available-?,borrowed=borrowed+? where id=?",q,q,row.get("id"));
        return Map.of("loanId",id,"lotId",row.get("id"),"outstanding",q,"department",row.get("department"));
    }
    static void confirm(Map<String,Object> in){
        if(!Objects.equals(in.get("department"),in.get("borrowerDept")))
            require(in.get("department").equals(in.get("confirmedByDepartment"))&&!text(in.get("confirmedBy")).isEmpty(),"跨部门借还须由库存归属部门确认");
    }
    private Map<String,Object> settle(String org,Map<String,Object> in,boolean loss) {
        var lot=lock(org,in);long q=qty(in.get("qty"),false),loan=number(in.get("loanId"));
        var rows=store.jdbc.queryForList("select outstanding,borrower_dept,details->>'date' as start from plm_crm_sample_loan where id=? and lot_id=? for update",loan,lot.get("id"));
        require(rows.size()==1&&rows.get(0).get("borrower_dept").equals(in.get("borrowerDept")),"原借用或借用部门不符");
        confirm(in);
        require(text(in.get("date")).compareTo(text(rows.get(0).get("start")))>=0,"办理日期早于借出日期");
        long left=number(rows.get(0).get("outstanding"))-q;
        require(left>=0,"超过该笔待还数量");
        long damaged=qty(in.get("damaged"),true),lost=loss?q:0;
        require(damaged+lost<=q,"损坏数超过本次收回数量");
        if(loss||damaged>0)required(in.get("reason"),"损坏或损失原因");
        store.jdbc.update("update plm_crm_sample_loan set outstanding=?,damaged=damaged+?,lost=lost+? where id=?",left,damaged,lost,loan);
        store.jdbc.update("update plm_crm_sample_lot set borrowed=borrowed-?,available=available+?,damaged=damaged+?,lost=lost+? where id=?",q,q-damaged-lost,damaged,lost,lot.get("id"));
        return Map.of("loanId",loan,"lotId",lot.get("id"),"outstanding",left,"department",lot.get("department"));
    }
    private Map<String,Object> correct(String org,Map<String,Object> in,boolean reassign){
        var lot=lock(org,in);required(in.get("reason"),"原因");
        if(reassign)store.jdbc.update("update plm_crm_sample_lot set custodian=? where id=?",required(in.get("custodian"),"新保管人"),lot.get("id"));
        else {
            long q=qty(in.get("qty"),false);
            require(lot.get("line_id")!=null&&lot.get("line_id").equals(in.get("lineId"))&&q<=number(lot.get("available")),"只能冲减该订单行尚未借出的好品");
            store.jdbc.update("update plm_crm_sample_lot set received=received-?,available=available-? where id=?",q,q,lot.get("id"));
        }
        return Map.of("lotId",lot.get("id"),"department",lot.get("department"));
    }

    @Transactional(readOnly=true)
    public Map<String,Object> read(String org,String view,Long id,Map<String,String> query){
        long cursor=number(query.get("cursor"));int size=(int)Math.min(500,Math.max(1,number(query.getOrDefault("size","200"))));
        var args=new ArrayList<Object>();args.add(org);args.add(cursor);
        String sql=switch(view) {
            case "changes","movements" -> """
                select seq as cursor,request_id as "requestId",action,body::text as facts,result::text as outcome,created_at as "createdAt"
                from plm_crm_sample_operation where org=? and seq>? and action not in ('departments','customer','withdraw-receipt')
                """;
            case "transfers" -> """
                select t.id as cursor,t.id as "transferId",t.department,t.site,t.qty,t.remaining,t.identity_id as "identityId",
                 h.name,h.code as "sampleCode",h.data->>'phoneName' as "phoneName",h.data->>'colorName' as "colorName",t.details::text as facts,d.name as "departmentName",sj.data->'dispatch'->>'tracking' as tracking
                from plm_crm_sample_transfer t join plm_partner_record h on h.record_id=t.identity_id
                left join plm_partner_record sj on sj.record_id=(t.details->>'shipmentId')::bigint
                join plm_crm_sample_department d on d.org=t.org and d.department=t.department where t.org=? and t.id>?
                """;
            case "loans","lots" -> """
                select l.id as "lotId",l.department,l.site,l.bin,l.custodian,l.line_id as "lineId",l.transfer_id as "transferId",
                 l.received,l.available,l.borrowed,l.damaged,l.lost,l.identity_id as "identityId",h.name,h.code as "sampleCode",
                 h.data->>'domain' as domain,h.data->>'phoneName' as "phoneName",h.data->>'colorName' as "colorName",
                 d.name as "departmentName",l.details->>'sku' as sku,l.details->>'orderNo' as "orderNo",p.short_code as prefix,
                 l.details->>'orderId' as "orderId",l.details->>'seriesId' as "seriesId",
                """+(view.equals("lots")?" l.id as cursor,l.details::text as facts ":"""
                 b.id as cursor,b.id as "loanId",b.borrower_dept as "borrowerDept",b.external_customer as "customerId",
                 b.outstanding,b.qty,b.due::text as due,b.lost as "loanLost",b.damaged as "loanDamaged",b.details::text as facts
                """)+"""
                 from plm_crm_sample_lot l join plm_partner_record h on h.record_id=l.identity_id
                 join plm_crm_sample_department d on d.org=l.org and d.department=l.department
                 left join plm_supplier_profile p on p.supplier_code=h.supplier_code
                """+(view.equals("lots")?" where l.org=? and l.id>?":" join plm_crm_sample_loan b on b.lot_id=l.id where l.org=? and b.id>?");
            default -> throw invalid("查询类型无效");
        };
        if(view.equals("loans")&&query.containsKey("loanId")){sql+=" and b.id=?";args.add(number(query.get("loanId")));}
        if(view.equals("transfers")&&query.containsKey("transferId")){sql+=" and t.id=?";args.add(number(query.get("transferId")));}
        if(id!=null){sql+=" and l.id=?";args.add(id);}
        if(!text(query.get("code")).isEmpty()&&view.equals("lots")){
            String submitted=query.get("code");
            var found=submitted.matches("batch-[0-9]+")?store.jdbc.queryForList("select record_id,kind,sample_identity_id from plm_partner_record where record_id=? and kind='sample' and deleted_flag=0",number(submitted.substring(6))):SampleCodes.lookup(store,submitted);require(found.size()==1,"样品码不存在");
            var row=found.get(0);sql+=" and l.identity_id=?";args.add("sample".equals(row.get("kind"))?row.get("sample_identity_id"):row.get("record_id"));
        }
        args.add(size+1);
        var rows=store.jdbc.queryForList(sql+" order by cursor limit ?",args.toArray());
        boolean more=rows.size()>size;if(more)rows.remove(size);
        for(var row:rows){
            var facts=decode(store.json,row.remove("facts"));
            if(row.containsKey("outcome"))row.putAll(decode(store.json,row.remove("outcome")));
            facts.remove("inputDigest");facts.remove("items");
            facts.forEach(row::putIfAbsent);
            if(view.equals("transfers")&&!row.containsKey("tracking"))row.put("tracking",facts.get("tracking"));
            if(row.containsKey("prefix")){row.put("originalSampleCode",row.get("sampleCode"));row.put("sampleCode",SampleCodes.display(row.get("sampleCode"),row.remove("prefix")));}
        }
        return Map.of("items",rows,"hasMore",more,"cursor",rows.isEmpty()?cursor:rows.get(rows.size()-1).get("cursor"));
    }
}
