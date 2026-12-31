package com.yuewei.plm.module.partner;

import com.yuewei.plm.module.integration.crm.productlisting.*;
import jakarta.validation.Validation;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CrmProductListingControllerTest {
    @Test void malformedRequestsFailValidationBeforeReachingService() throws Exception {
        var service=mock(PartnerCrmListingApplicationService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new PartnerCrmListingController(service)).build();
        for(String body:List.of("{}","{\"requestId\":\"valid-request\",\"items\":[null]}",
            "{\"requestId\":\"valid-request\",\"items\":[{\"listingId\":88,\"snapshotVersion\":\""+"a".repeat(64)+"\",\"internalSkuIds\":[null]}]}")) {
            mvc.perform(post("/api/v1/partner-operations/catalog/listings/crm-pushes").contentType("application/json").content(body)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }
    @Test void selectedIdsAndVersionAreForwardedWithoutClientMasterData() throws Exception {
        var service=mock(PartnerCrmListingApplicationService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new PartnerCrmListingController(service)).build();
        mvc.perform(post("/api/v1/partner-operations/catalog/listings/crm-pushes").contentType("application/json")
            .content("{\"requestId\":\"valid-request\",\"items\":[{\"listingId\":88,\"snapshotVersion\":\""+"a".repeat(64)+"\",\"internalSkuIds\":[101]}]}"))
            .andExpect(status().isOk());
        verify(service).submit("valid-request",List.of(Map.of("listingId",88L,"snapshotVersion","a".repeat(64),"internalSkuIds",List.of(101L))));
    }
    @Test void sendsTheConfirmedCrmPublicationFromTheHttpRequest() throws Exception {
        var service = mock(PartnerCrmListingApplicationService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new PartnerCrmListingController(service)).build();
        var expected = new CrmListingPublication(new CrmListingPublication.Target("product-1", "series-1", "合作款"),
                "CRM", "template-1", 2, null, null, null, "EXTERNAL_PURCHASE", false,
                List.of(), List.of(), new CrmListingPublication.Sales(false, false, List.of("NO_PRINT")),
                Map.of(101L, new CrmListingPublication.Sku(new BigDecimal("55.25"), null, null, null,
                        Map.of("length", "12"), null, null, null)), false);
        mvc.perform(post("/api/v1/partner-operations/catalog/listings/crm-pushes").contentType("application/json")
                .content("""
                        {"requestId":"valid-request","items":[{"listingId":88,"snapshotVersion":"%s","internalSkuIds":[101],
                         "publication":{"target":{"crmProductId":"product-1","productSeriesId":"series-1","productName":"合作款"},
                         "catalogMode":"CRM","templateId":"template-1","templateRevision":2,"source":"EXTERNAL_PURCHASE","supplierIds":[],"tagIds":[],
                         "sales":{"mold":false,"production":false,"orderModes":["NO_PRINT"]},
                         "skus":{"101":{"basePrice":55.25,"specValues":{"length":"12"}}}}}]}
                        """.formatted("a".repeat(64))))
                .andExpect(status().isOk());
        verify(service).submit("valid-request", List.of(Map.of("listingId", 88L, "snapshotVersion", "a".repeat(64),
                "internalSkuIds", List.of(101L), "publication", expected)));
    }
    @Test void requestCapsAreEnforcedIncludingNestedSkuLimit() {
        try(var factory=Validation.buildDefaultValidatorFactory()) {
            var validator=factory.getValidator();
            var item=new PartnerCrmListingController.Item(88,"a".repeat(64),Collections.nCopies(101,101L));
            assertThat(validator.validate(new PartnerCrmListingController.Push("valid-request",List.of(item)))).isNotEmpty();
            assertThat(validator.validate(new PartnerCrmListingController.Push("valid-request",Collections.nCopies(21,item)))).isNotEmpty();
        }
    }
}
