package com.yuewei.plm.module.integration.erp.catalog;

import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogClient.Group;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogSources.Source;

record ErpCatalogPlan(Action action, Source source, String group, String parent, boolean branch,
                      String unit, String specification, Group priorGroup, String priorItemName) {
    enum Action {
        LINK_GROUP, CREATE_GROUP, UPDATE_GROUP, LINK_ITEM, CREATE_ITEM, UPDATE_ITEM;

        boolean item() {
            return this == LINK_ITEM || this == CREATE_ITEM || this == UPDATE_ITEM;
        }
    }

    String objectKey() {
        return action.item() ? "item:" + source.code() : "group:" + source.group().key();
    }

    String code() {
        return action.item() ? source.code() : source.group().code();
    }

    String label() {
        return action.item() ? source.label() : source.group().label();
    }

    record Result(String state, String erpKey, String previousKey, String note, boolean needsItemCheck) {
        static Result success(String key, String previous, String note) {
            return new Result("succeeded", key, previous, note, false);
        }

        static Result review(String key, String previous, String note) {
            return new Result("review", key, previous, note, false);
        }

        static Result failed(String note) {
            return new Result("failed", "", "", note, false);
        }

        static Result checkItem(String note) {
            return new Result("failed", "", "", note, true);
        }
    }
}
