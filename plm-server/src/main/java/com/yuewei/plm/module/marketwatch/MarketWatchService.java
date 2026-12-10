package com.yuewei.plm.module.marketwatch;

import com.yuewei.plm.common.constant.ErrorCodeConstants;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.module.marketwatch.MarketWatchTypes.BulkUpdate;
import com.yuewei.plm.module.marketwatch.MarketWatchTypes.UpdateItem;
import com.yuewei.plm.module.pilot.PilotAccessService;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.MultiValueMap;

@Service
@RequiredArgsConstructor
public class MarketWatchService {
    private final MarketWatchClient client;
    private final PilotAccessService access;

    public Map<String,Object> config() {
        CurrentUser actor = access.actor();
        return Map.of("enabled",client.enabled(),"writable",canWrite(actor),"administrator",actor.allPermissions());
    }

    public Map<String,Object> health() { readGate(); return client.health(); }
    public Map<String,Object> update(String kind,long id,UpdateItem update) {
        writeGate();
        Map<String,Object> payload = new LinkedHashMap<>();
        if (update.status()!=null) payload.put("status",update.status());
        if (update.badge()!=null) payload.put("badge",update.badge());
        if (update.saleStatus()!=null) payload.put("saleStatus",update.saleStatus());
        return client.update(kind,id,payload);
    }

    public Map<String,Object> bulk(BulkUpdate update) {
        writeGate();
        Map<String,Object> payload = new LinkedHashMap<>();
        payload.put("kind",update.kind());payload.put("ids",update.ids());
        if (update.status()!=null) payload.put("status",update.status());
        if (update.badge()!=null) payload.put("badge",update.badge());
        if (update.saleStatus()!=null) payload.put("saleStatus",update.saleStatus());
        return client.bulk(payload);
    }

    public MarketWatchClient.CsvFile export(MultiValueMap<String,String> query) {
        readGate();
        access.requirePermission("market-watch:export");
        return client.export(query);
    }

    private CurrentUser readGate() {
        if(!client.enabled()) throw new BusinessException(ErrorCodeConstants.RESOURCE_NOT_FOUND,"开模申请市场来源未启用");
        CurrentUser actor=access.actor();
        access.requirePermission("market-watch:view");
        return actor;
    }

    private CurrentUser writeGate() {
        CurrentUser actor=readGate();
        if(!canWrite(actor)) throw new BusinessException(ErrorCodeConstants.FORBIDDEN,"只有市场负责人或管理员可以维护监控数据");
        return actor;
    }

    private boolean canWrite(CurrentUser actor) {
        return actor.allPermissions() || access.hasPermission("market-watch:write")&&access.fieldGroups().contains("market");
    }

}
