package com.pharmassist.backend.search;

import java.util.List;
import java.util.Set;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/medications")
public class MedicationSearchController {
    private static final Set<String> PARAMETERS = Set.of("query", "filter", "sortBy");
    private final MedicationSearchService service;

    MedicationSearchController(MedicationSearchService service) {
        this.service = service;
    }

    @GetMapping(value = "/search", produces = MediaType.APPLICATION_JSON_VALUE)
    public MedicationSearchResponse search(@RequestParam MultiValueMap<String, String> parameters) {
        for (var entry : parameters.entrySet()) {
            List<String> values = entry.getValue();
            if (!PARAMETERS.contains(entry.getKey()) || values.size() != 1) {
                throw new MedicationSearchRequest.InvalidInput("INVALID_PARAMETER", "parameters", "unsupported-or-repeated",
                        "Yalnızca tek query, filter ve sortBy değeri kullanılabilir.");
            }
        }
        return service.search(MedicationSearchRequest.parse(parameters.getFirst("query"),
                parameters.getFirst("filter"), parameters.getFirst("sortBy")));
    }

    @ExceptionHandler(MedicationSearchRequest.InvalidInput.class)
    ResponseEntity<SearchError> invalidInput(MedicationSearchRequest.InvalidInput error) {
        return ResponseEntity.badRequest().body(new SearchError(error.code, error.getMessage(), error.parameter, error.reason));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<SearchError> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new SearchError("SEARCH_UNAVAILABLE", "İlaç arama hizmeti şu anda kullanılamıyor.", null, null));
    }

    public record SearchError(String code, String message, String parameter, String reason) { }
}
