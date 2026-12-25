package com.yuewei.plm.module.code.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CodeItemSaveDTO {
    @Min(0)
    private Long version;
    @Size(max = 1000)
    private String reason;
    @NotBlank
    @Size(max = 64)
    private String codeType;
    @NotBlank
    @Size(max = 64)
    private String codeValue;
    @NotBlank
    @Size(max = 128)
    private String codeName;
    @Size(max = 128)
    private String codeNameZh;
    @Size(max = 128)
    private String codeNameEn;
    @Size(max = 128)
    private String codeNameEs;
    @NotNull
    @Min(0)
    private Integer sortOrder;
    @jakarta.validation.Valid
    private com.yuewei.plm.module.moldreference.PhoneModelReferenceTypes.NewCodePhone phoneRegistration;
}
