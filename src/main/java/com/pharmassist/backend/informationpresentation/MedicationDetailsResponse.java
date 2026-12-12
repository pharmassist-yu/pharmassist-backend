package com.pharmassist.backend.informationpresentation;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Mirrors the client's {@code MedicationDetails} type. Clinical fields with no source in the
 * current schema are sent as {@code null} (tags as an empty list) so the screen shows them as
 * missing instead of inventing content.
 */
public record MedicationDetailsResponse(
        String id,
        String name,
        String verificationStatus,
        FieldVerification fieldVerification,
        List<ActiveIngredient> activeIngredients,
        String pharmaceuticalForm,
        String routeOfAdministration,
        String overview,
        Object dosage,
        List<String> commonSideEffects,
        List<String> precautions,
        List<Object> tags,
        List<Source> sources) {

    public record FieldVerification(String name, String pharmaceuticalForm, String routeOfAdministration) { }

    public record ActiveIngredient(String name, String strength, String verificationStatus) { }

    public record Source(
            String id,
            String title,
            @JsonInclude(JsonInclude.Include.NON_NULL) String publisher,
            String documentType,
            String lastUpdated,
            String url,
            String verificationStatus) { }
}
