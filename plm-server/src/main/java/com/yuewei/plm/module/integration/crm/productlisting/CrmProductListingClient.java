package com.yuewei.plm.module.integration.crm.productlisting;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

public interface CrmProductListingClient {
    record Delivery(long taskId, long productId) {}
    record SkuReceipt(String crmSkuId, boolean listed, String itemCode) {
        public SkuReceipt(String crmSkuId, boolean listed) { this(crmSkuId, listed, ""); }
    }
    record PublicationReceipt(String crmProductId, Map<Long, SkuReceipt> skus, String imageStatus, List<String> imageUrls) {
        public PublicationReceipt(String crmProductId, Map<Long, SkuReceipt> skus) { this(crmProductId, skus, "", List.of()); }
    }

    boolean ready();
    String upsertProduct(Delivery delivery, Map<String, Object> product);
    SkuReceipt upsertSku(Delivery delivery, String crmProductId, Map<String, Object> sku);
    JsonNode catalog();
    JsonNode candidates(String keyword, int page);
    Map<String, Object> publicationTarget(long productId, CrmListingPublication.Target selected);
    PublicationReceipt publish(Delivery delivery, Map<String, Object> product, List<Map<String, Object>> skus,
                               CrmListingPublication publication, String previouslyAcceptedProductId);

    class DeliveryException extends RuntimeException {
        private final boolean retryable;

        public DeliveryException(boolean retryable) {
            this(retryable, "CRM 未确认接收，请核对或重试");
        }

        public DeliveryException(boolean retryable, String message) {
            super(message);
            this.retryable = retryable;
        }

        public boolean retryable() { return retryable; }
    }
}
