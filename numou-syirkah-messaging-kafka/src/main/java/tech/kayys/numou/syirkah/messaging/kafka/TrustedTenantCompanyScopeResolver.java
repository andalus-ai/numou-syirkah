package tech.kayys.numou.syirkah.messaging.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;

/**
 * Resolves tenant/company scope using trusted deployment security context.
 * Implementations must validate a signed producer claim, trusted topic/partition
 * routing, or an equivalent authenticated mapping. Plain Kafka headers are
 * untrusted input and must never be used as authorization by themselves.
 */
@FunctionalInterface
public interface TrustedTenantCompanyScopeResolver {
    TrustedTenantCompanyScope resolve(ConsumerRecord<String, byte[]> record) throws Exception;
}
