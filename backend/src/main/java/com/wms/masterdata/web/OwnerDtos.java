package com.wms.masterdata.web;

import com.wms.masterdata.domain.Owner;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Request and response bodies of /api/v1/owners. */
public final class OwnerDtos {

    private OwnerDtos() {
    }

    public record OwnerRequest(@NotBlank @Size(max = 30) @Pattern(regexp = "[A-Za-z0-9_-]+") String code,
                               @NotBlank @Size(max = 255) String name,
                               @Size(max = 20) String taxCode,
                               @Size(max = 20) String phone,
                               @Email @Size(max = 150) String email,
                               String address,
                               String note,
                               Boolean isActive,
                               Long version) {
    }

    public record OwnerResponse(Long id, String code, String name, String taxCode, String phone, String email,
                                String address, String note, boolean isActive, Long version) {
        public static OwnerResponse of(Owner o) {
            return new OwnerResponse(o.getId(), o.getCode(), o.getName(), o.getTaxCode(), o.getPhone(), o.getEmail(),
                    o.getAddress(), o.getNote(), o.getIsActive(), o.getVersion());
        }
    }
}
