package tech.kayys.numou.syirkah.domain.calculation;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** A reviewed loss classification; it is not itself a partner debt determination. */
public record LossClassification(
        LossCause cause,
        List<String> evidenceRefs,
        String classifiedBy,
        Instant classifiedAt,
        String decisionReference) {

    public LossClassification {
        Objects.requireNonNull(cause, "cause");
        evidenceRefs = List.copyOf(Objects.requireNonNull(evidenceRefs, "evidenceRefs")).stream()
                .map(ref -> required(ref, "lossEvidenceRef")).distinct().sorted().toList();
        if (cause == LossCause.NOT_APPLICABLE) {
            if (!evidenceRefs.isEmpty() || classifiedBy != null || classifiedAt != null || decisionReference != null)
                throw new IllegalArgumentException("NOT_APPLICABLE must not contain loss review metadata");
        } else {
            if (evidenceRefs.isEmpty()) throw new IllegalArgumentException("Loss classification requires evidence");
            classifiedBy = required(classifiedBy, "classifiedBy");
            Objects.requireNonNull(classifiedAt, "classifiedAt");
            decisionReference = required(decisionReference, "decisionReference");
        }
    }

    public static LossClassification notApplicable() {
        return new LossClassification(LossCause.NOT_APPLICABLE, List.of(), null, null, null);
    }

    public static LossClassification reviewed(LossCause cause, List<String> evidenceRefs,
            String classifiedBy, Instant classifiedAt, String decisionReference) {
        if (cause == LossCause.NOT_APPLICABLE) throw new IllegalArgumentException("Use notApplicable()");
        return new LossClassification(cause, evidenceRefs, classifiedBy, classifiedAt, decisionReference);
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        String normalized = value.trim();
        if (normalized.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return normalized;
    }
}
