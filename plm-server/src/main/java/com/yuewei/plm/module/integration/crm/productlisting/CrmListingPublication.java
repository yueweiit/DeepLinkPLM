package com.yuewei.plm.module.integration.crm.productlisting;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public record CrmListingPublication(
        @Valid Target target,
        @NotBlank @Size(max = 32) String templateId,
        @Positive int templateRevision,
        @NotNull @Pattern(regexp = "SELF_DEVELOPED|EXTERNAL_PURCHASE") String source,
        boolean hasVersion,
        @NotNull @Size(max = 100) List<@NotBlank @Size(max = 32) String> supplierIds,
        @NotNull @Size(max = 100) List<@NotBlank @Size(max = 64) String> tagIds,
        @NotNull @Valid Sales sales,
        @NotEmpty @Size(max = 100) Map<@Positive Long, @NotNull @Valid Sku> skus) {

    public record Target(@NotBlank @Size(max = 32) String crmProductId,
                         @NotBlank @Size(max = 32) String productSeriesId,
                         @NotBlank @Size(max = 255) String productName) {}

    public record Sales(boolean mold, boolean production,
                        @NotEmpty @Size(max = 5) List<@NotBlank @Size(max = 20) String> orderModes) {}

    public record Sku(@DecimalMin("0") @Digits(integer = 12, fraction = 4) BigDecimal basePrice,
                      @Size(max = 50) String version, @Size(max = 128) String comboName,
                      @Pattern(regexp = "1|2") String moldStatus,
                      @NotNull @Size(max = 100) Map<@NotBlank @Size(max = 128) String, @NotNull @Size(max = 500) String> specValues,
                      @Size(max = 100) Map<@NotBlank @Size(max = 128) String, @NotNull @Valid CodeGroupValue> codeGroupValues) {
        public Sku(BigDecimal basePrice, String version, String comboName, String moldStatus,
                   Map<String,String> specValues) {
            this(basePrice, version, comboName, moldStatus, specValues, Map.of());
        }
    }

    public record CodeGroupValue(@NotBlank @Size(max = 128) String code,
                                 @NotBlank @Size(max = 255) String name) {}
}
