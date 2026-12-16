package com.yuewei.plm.module.integration.crm.productlisting;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.infrastructure.storage.StorageClient;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import static com.yuewei.plm.module.partner.PartnerValues.number;

@Service
@RequiredArgsConstructor
public class CrmProductListingPhotos {
    private final CrmProductListingProperties properties;
    private final JdbcTemplate jdbc;
    private final StorageClient storage;

    record Photo(Resource content, String contentType) {}
    private record TaskPhoto(Photo photo, UUID token) {}

    public boolean configured() {
        return baseUrl().isPresent();
    }

    public List<String> urls(long taskId, List<Map<String, Object>> photos) {
        String base = baseUrl().orElseThrow(() -> new CrmProductListingClient.DeliveryException(false,
                "请配置 CRM 可访问的 PLM 商品图片地址"));
        var urls = new ArrayList<String>();
        for (var photo : photos) {
            long fileId = number(photo.get("id"));
            var file = load(taskId, fileId, null).orElseThrow(() -> new CrmProductListingClient.DeliveryException(false,
                    "商品图片 " + fileId + " 已变化或不可外发"));
            urls.add(base + CrmProductListingPhotoController.PATH + "/" + taskId + "/" + fileId
                    + "?token=" + file.token());
        }
        if (urls.isEmpty()) throw new CrmProductListingClient.DeliveryException(false, "缺少有效的商品图片");
        return urls;
    }

    Optional<Photo> read(long taskId, long fileId, String proof) {
        if (proof == null || proof.length() != 36) return Optional.empty();
        try {
            return load(taskId, fileId, UUID.fromString(proof)).map(TaskPhoto::photo);
        } catch (IllegalArgumentException malformedToken) {
            return Optional.empty();
        }
    }

    private Optional<TaskPhoto> load(long taskId, long fileId, UUID token) {
        var files = jdbc.queryForList("""
                select a.storage_key, a.content_type, t.photo_token
                from plm_crm_listing_task t
                join plm_partner_record l on l.record_id=t.listing_id and l.kind='listing' and l.deleted_flag=0
                join plm_partner_record p on p.record_id=t.product_id and p.kind='product' and p.deleted_flag=0
                cross join lateral jsonb_array_elements(t.snapshot #> '{product,photos}') r
                join plm_attachment a on a.attachment_id::text=r->>'id'
                where t.task_id=? and a.attachment_id=? and a.deleted_flag=0
                  and (cast(? as uuid) is null or t.photo_token=?)
                  and a.version_no is not distinct from r->>'version' and a.checksum is not distinct from r->>'checksum'
                  and a.content_type in ('image/jpeg','image/png','image/webp','image/gif','image/avif')
                  and exists (select 1 from plm_partner_file f where f.attachment_id=a.attachment_id
                              and f.record_id in (t.listing_id,t.product_id) and f.purpose='photo')
                  and not exists (select 1 from plm_partner_file f where f.attachment_id=a.attachment_id
                                  and f.purpose in ('financial','cooperation_cost'))
                """, taskId, fileId, token, token);
        if (files.size() != 1) return Optional.empty();
        var file = files.get(0);
        try {
            var resource = storage.loadAsResource((String) file.get("storage_key"));
            return Optional.of(new TaskPhoto(new Photo(resource, (String) file.get("content_type")),
                    (UUID) file.get("photo_token")));
        } catch (BusinessException missing) {
            return Optional.empty();
        }
    }

    private Optional<String> baseUrl() {
        try {
            var uri = URI.create(properties.getPhotoBaseUrl().strip());
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getRawQuery() == null && uri.getRawFragment() == null && !uri.toASCIIString().contains(",")) {
                return Optional.of(uri.toASCIIString().replaceAll("/+$", ""));
            }
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
        return Optional.empty();
    }
}
