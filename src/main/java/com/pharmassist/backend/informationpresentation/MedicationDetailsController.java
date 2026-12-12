package com.pharmassist.backend.informationpresentation;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/medications")
public class MedicationDetailsController {
    private final MedicationDetailsService service;

    MedicationDetailsController(MedicationDetailsService service) {
        this.service = service;
    }

    @GetMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> details(@PathVariable String id) {
        var parsed = MedicationDetailsService.parseId(id);
        if (parsed.isEmpty()) {
            return ResponseEntity.badRequest().body(new DetailsError("INVALID_MEDICATION_ID",
                    "İlaç kimliği pozitif bir tam sayı olmalıdır.", "id", "invalid"));
        }
        // Absent and not-visible records answer alike, so hidden records are not disclosed.
        return service.find(parsed.get()).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(new DetailsError(
                        "MEDICATION_NOT_FOUND", "İlaç kaydı bulunamadı.", "id", "not-found")));
    }

    @ExceptionHandler({DataAccessException.class, CannotCreateTransactionException.class})
    ResponseEntity<DetailsError> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new DetailsError("DETAILS_UNAVAILABLE",
                "İlaç detay hizmeti şu anda kullanılamıyor.", null, null));
    }

    /** Same error shape as medication search: code, message, parameter, reason. */
    public record DetailsError(String code, String message, String parameter, String reason) { }
}
