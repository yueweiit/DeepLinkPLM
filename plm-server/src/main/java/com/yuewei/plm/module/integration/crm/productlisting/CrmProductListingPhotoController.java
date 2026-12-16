package com.yuewei.plm.module.integration.crm.productlisting;

import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping(CrmProductListingPhotoController.PATH)
public class CrmProductListingPhotoController {
    public static final String PATH = "/api/v1/integrations/crm/partner-listing-photos";
    private final CrmProductListingPhotos photos;

    @GetMapping("/{taskId}/{fileId}")
    public ResponseEntity<Resource> read(@PathVariable long taskId, @PathVariable long fileId,
                                         @RequestParam(required = false) String token) {
        return photos.read(taskId, fileId, token).map(photo -> ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType(photo.contentType()))
                .header("X-Content-Type-Options", "nosniff")
                .body(photo.content())).orElseGet(() -> ResponseEntity.notFound().build());
    }
}
