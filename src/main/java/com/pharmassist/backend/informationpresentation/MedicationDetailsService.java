package com.pharmassist.backend.informationpresentation;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.pharmassist.backend.informationpresentation.MedicationDetailsResponse.ActiveIngredient;
import com.pharmassist.backend.informationpresentation.MedicationDetailsResponse.FieldVerification;
import com.pharmassist.backend.informationpresentation.MedicationDetailsResponse.Source;

@Service
class MedicationDetailsService {
    static final String VERIFIED = "verified";
    static final String UNVERIFIED = "unverified";
    static final String MISSING = "missing";
    private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,17}");

    private final MedicationDetailsRepository repository;

    MedicationDetailsService(MedicationDetailsRepository repository) {
        this.repository = repository;
    }

    /** Positive decimal IDs only, at most 18 digits so every accepted value fits in a long. */
    static Optional<Long> parseId(String raw) {
        return raw != null && ID.matcher(raw).matches() ? Optional.of(Long.parseLong(raw)) : Optional.empty();
    }

    @Transactional(readOnly = true)
    Optional<MedicationDetailsResponse> find(long id) {
        return repository.findVisibleProduct(id).map(product -> {
            List<ActiveIngredient> ingredients = repository.ingredients(id).stream()
                    .map(row -> new ActiveIngredient(row.name(), row.strength(), field(row.verificationStatus())))
                    .toList();
            List<String> routes = repository.routes(id);
            String route = routes.isEmpty() ? null : String.join(", ", routes);
            List<Source> sources = repository.sources(id).stream().map(MedicationDetailsService::source).toList();
            return new MedicationDetailsResponse(Long.toString(product.id()), product.name(),
                    overall(product.validationStatus()),
                    new FieldVerification(field(product.nameStatus()), field(product.formStatus()),
                            route == null ? MISSING : field(product.routeStatus())),
                    ingredients, product.form(), route, null, null, null, null, List.of(), sources);
        });
    }

    /** The repository gates VERIFIED records with an approved record review; DRAFT stays unverified. */
    static String overall(String validationStatus) {
        return "VERIFIED".equals(validationStatus) ? VERIFIED : UNVERIFIED;
    }

    /** Map effective review-backed statuses to the client vocabulary; absent values are missing. */
    static String field(String status) {
        if (status == null) {
            return MISSING;
        }
        return "VERIFIED".equals(status) ? VERIFIED : UNVERIFIED;
    }

    // SCRUM-111 reviews product fields, without a source_id or per-document approval outcome.
    // A product review or a document date cannot establish that a source document is verified.
    private static Source source(MedicationDetailsRepository.SourceRow row) {
        return new Source(Long.toString(row.id()), row.title(), publisher(row.url()), documentType(row.documentType()),
                row.versionDate() == null ? null : row.versionDate().toString(), row.url(), UNVERIFIED);
    }

    static String documentType(String type) {
        return switch (type) {
            case "SMPC_KUB" -> "KÜB";
            case "PIL_KT" -> "KT";
            default -> type;
        };
    }

    /** TİTCK only when the document is actually hosted on titck.gov.tr; otherwise no publisher is claimed. */
    static String publisher(String url) {
        try {
            String host = url == null ? null : URI.create(url.trim()).getHost();
            if (host == null) {
                return null;
            }
            host = host.toLowerCase(Locale.ROOT);
            return host.equals("titck.gov.tr") || host.endsWith(".titck.gov.tr") ? "TİTCK" : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
