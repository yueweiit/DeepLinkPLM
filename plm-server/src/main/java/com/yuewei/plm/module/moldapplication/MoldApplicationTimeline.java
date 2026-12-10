package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static com.yuewei.plm.module.moldapplication.MoldApplicationForms.ZONE;
import static com.yuewei.plm.module.moldapplication.MoldApplicationForms.date;
import static com.yuewei.plm.module.moldapplication.MoldApplicationForms.text;

final class MoldApplicationTimeline {
    private MoldApplicationTimeline() {}

    private record OperationKey(Instant minute, String type, String userId, String result, String remark) {}

    static Map<JsonNode, String> operationNames(JsonNode legacy, JsonNode detail) {
        if (detail == null || !detail.path("operationRecords").isArray()) {
            return Map.of();
        }
        Duration timeCorrection = timeCorrection(legacy.path("create_time"), detail.path("createTime"));
        if (timeCorrection == null) {
            return Map.of();
        }

        var original = groupOperations(legacy.path("operation_records"), false, Duration.ZERO);
        var reported = groupOperations(detail.path("operationRecords"), true, timeCorrection);
        Map<JsonNode, String> names = new HashMap<>();
        for (var entry : original.entrySet()) {
            var matching = reported.get(entry.getKey());
            if (matching == null || matching.size() != entry.getValue().size()) {
                continue;
            }
            String name = text(matching.get(0).path("showName"));
            if (name != null && matching.stream().allMatch(operation -> name.equals(text(operation.path("showName"))))) {
                entry.getValue().forEach(operation -> names.put(operation, name));
            }
        }
        return names;
    }

    private static Duration timeCorrection(JsonNode legacyCreated, JsonNode reportedCreated) {
        var legacy = date(text(legacyCreated));
        var reported = date(text(reportedCreated));
        if (legacy == null || reported == null) {
            return null;
        }
        Instant legacyMinute = legacy.toInstant().truncatedTo(ChronoUnit.MINUTES);
        Instant reportedMinute = reported.toInstant().truncatedTo(ChronoUnit.MINUTES);
        if (legacyMinute.equals(reportedMinute)) {
            return Duration.ZERO;
        }
        // Some instance details mark Shanghai wall time with "Z". Confirm the offset using the same instance's creation time.
        var legacyWallTime = legacyMinute.atZone(ZONE).toLocalDateTime();
        var reportedWallTime = reported.truncatedTo(ChronoUnit.MINUTES).toLocalDateTime();
        return legacyWallTime.equals(reportedWallTime) ? Duration.between(reportedMinute, legacyMinute) : null;
    }

    private static Map<OperationKey, List<JsonNode>> groupOperations(JsonNode operations, boolean modern, Duration correction) {
        Map<OperationKey, List<JsonNode>> groups = new HashMap<>();
        for (var operation : operations) {
            var occurredAt = date(text(operation.path("date")));
            String type = text(operation.path(modern ? "type" : "operation_type"));
            if (occurredAt == null || type == null) {
                continue;
            }
            var minute = occurredAt.toInstant().plus(correction).truncatedTo(ChronoUnit.MINUTES);
            var key = new OperationKey(minute, type, text(operation.path(modern ? "userId" : "userid")),
                text(operation.path(modern ? "result" : "operation_result")), text(operation.path("remark")));
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(operation);
        }
        return groups;
    }
}
