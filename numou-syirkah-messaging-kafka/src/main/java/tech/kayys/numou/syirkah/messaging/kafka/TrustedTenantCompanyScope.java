package tech.kayys.numou.syirkah.messaging.kafka;

import java.util.Objects;

/** Tenant/company scope resolved by a trusted consumer-side security boundary. */
public record TrustedTenantCompanyScope(String tenantId, String companyId) {
    public TrustedTenantCompanyScope {
        tenantId = required(tenantId, "tenantId");
        companyId = required(companyId, "companyId");
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}
