package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class MoldApplicationTimelineTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void matchesNamedOperationsWhenDingTalkReturnsShanghaiTimeAtMinutePrecision() throws Exception {
        var legacy = json.readTree("""
            {"create_time":"2026-09-29 11:35:43","operation_records":[
              {"date":"2026-09-29 11:35:58","operation_type":"EXECUTE_TASK_NORMAL","userid":"actor","operation_result":"AGREE","remark":"同意"},
              {"date":"2026-09-29 11:35:59","operation_type":"EXECUTE_TASK_NORMAL","userid":"actor","operation_result":"AGREE","remark":"已发送"}
            ]}
            """);
        var detail = json.readTree("""
            {"createTime":"2026-09-29T11:35Z","operationRecords":[
              {"date":"2026-09-29T11:35Z","type":"EXECUTE_TASK_NORMAL","userId":"actor","result":"AGREE","remark":"已发送","showName":"发送工程图"},
              {"date":"2026-09-29T11:35Z","type":"EXECUTE_TASK_NORMAL","userId":"actor","result":"AGREE","remark":"同意","showName":"市场审批开模与否"}
            ]}
            """);
        JsonNode operations = legacy.path("operation_records");
        assertThat(MoldApplicationTimeline.operationNames(legacy, detail))
            .containsOnly(
                java.util.Map.entry(operations.get(0), "市场审批开模与否"),
                java.util.Map.entry(operations.get(1), "发送工程图"));
        assertThat(operations.get(0).path("date").asText()).isEqualTo("2026-09-29 11:35:58");
        assertThat(operations.get(0).has("node_name")).isFalse();
    }

    @Test
    void leavesAmbiguousAndMissingNamesForTheExistingTimeline() throws Exception {
        var legacy = json.readTree("""
            {"create_time":"2026-09-29 11:35:43","operation_records":[
              {"date":"2026-09-29 11:35:58","operation_type":"EXECUTE_TASK_NORMAL","userid":"actor","operation_result":"AGREE"},
              {"date":"2026-09-29 11:35:59","operation_type":"EXECUTE_TASK_NORMAL","userid":"actor","operation_result":"AGREE"},
              {"date":"2026-09-29 11:35:59","operation_type":"PROCESS_CC","userid":"actor","operation_result":"NONE"}
            ]}
            """);
        var detail = json.readTree("""
            {"createTime":"2026-09-29T03:35Z","operationRecords":[
              {"date":"2026-09-29T03:35Z","type":"EXECUTE_TASK_NORMAL","userId":"actor","result":"AGREE","showName":"市场审批"},
              {"date":"2026-09-29T03:35Z","type":"EXECUTE_TASK_NORMAL","userId":"actor","result":"AGREE","showName":"工程审批"},
              {"date":"2026-09-29T03:35Z","type":"PROCESS_CC","userId":"actor","result":"NONE","showName":"项目抄送"}
            ]}
            """);
        assertThat(MoldApplicationTimeline.operationNames(legacy, detail))
            .containsOnly(java.util.Map.entry(legacy.path("operation_records").get(2), "项目抄送"));
        assertThat(MoldApplicationTimeline.operationNames(legacy, null)).isEmpty();
    }
}
