package de.campusshop.dispatch.controller;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.dto.ProblemReport;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.exception.ManifestValidationException;
import de.campusshop.dispatch.exception.ShipmentNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Plain unit tests for {@link ProblemReportAdvice}: each handler is called directly (they are
 * package-private) with a fixed clock and a {@link MockHttpServletRequest}, and the resulting status
 * and {@link ProblemReport} are checked. No Spring context is started.
 *
 * Which handler Spring picks for which exception (e.g. MismatchedInputException vs
 * JsonProcessingException) is not tested here; ShipmentApiIntegrationTest covers that end to end.
 */
class ProblemReportAdviceTest {

    private final Instant now = Instant.parse("2026-12-01T10:00:00Z");
    private ProblemReportAdvice advice;

    @BeforeEach
    void setUp() {
        advice = new ProblemReportAdvice(Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void validationFailureIs400WithTheViolations() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/dispatch/manifests");
        ManifestValidationException ex = new ManifestValidationException(List.of("carrier.carrierId: must not be blank", "parcels: must not be empty"));
        ResponseEntity<ProblemReport> response = advice.invalid(ex, request);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        ProblemReport body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.errorCode()).isEqualTo("VALIDATION_FAILED");
        assertThat(body.detail()).isEqualTo("Manifest validation failed");
        assertThat(body.path()).isEqualTo("/dispatch/manifests");
        assertThat(body.occurredAt()).isEqualTo(now);
        assertThat(body.violations()).containsExactly("carrier.carrierId: must not be blank", "parcels: must not be empty");
        System.out.println("ManifestValidationException -> 400 VALIDATION_FAILED with 2 violations");
    }

    @Test
    void wrongTypedFieldIs400ValidationFailedWithThePathReference() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/dispatch/manifests");
        MismatchedInputException ex = MismatchedInputException.from((JsonParser) null, LocalDate.class, "not a date");
        ex.prependPath(DispatchManifest.class, "dispatchDate");
        ResponseEntity<ProblemReport> response = advice.mismatched(ex, request);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        ProblemReport body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.errorCode()).isEqualTo("VALIDATION_FAILED");
        assertThat(body.detail()).isEqualTo("Manifest field has the wrong type");
        assertThat(body.path()).isEqualTo("/dispatch/manifests");
        assertThat(body.occurredAt()).isEqualTo(now);
        assertThat(body.violations()).containsExactly(ex.getPathReference());
        assertThat(body.violations().get(0)).contains("dispatchDate");
        System.out.println("MismatchedInputException -> 400 VALIDATION_FAILED, violation " + body.violations().get(0));
    }

    @Test
    void unreadableJsonIs400MalformedManifest() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/dispatch/manifests");
        JsonParseException ex = new JsonParseException((JsonParser) null, "Unexpected end-of-input");
        ResponseEntity<ProblemReport> response = advice.malformed(ex, request);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        ProblemReport body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.errorCode()).isEqualTo("MALFORMED_MANIFEST");
        assertThat(body.detail()).isEqualTo("Manifest is not valid JSON");
        assertThat(body.path()).isEqualTo("/dispatch/manifests");
        assertThat(body.occurredAt()).isEqualTo(now);
        assertThat(body.violations()).isEmpty();
        System.out.println("JsonParseException -> 400 MALFORMED_MANIFEST");
    }

    @Test
    void duplicateManifestIs409() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/dispatch/manifests");
        ResponseEntity<ProblemReport> response = advice.duplicate(new DuplicateManifestException("M-1"), request);
        assertThat(response.getStatusCode().value()).isEqualTo(409);
        ProblemReport body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.errorCode()).isEqualTo("DUPLICATE_MANIFEST");
        assertThat(body.detail()).isEqualTo("Manifest M-1 has already been registered");
        assertThat(body.path()).isEqualTo("/dispatch/manifests");
        assertThat(body.occurredAt()).isEqualTo(now);
        assertThat(body.violations()).isEmpty();
        System.out.println("DuplicateManifestException -> 409 DUPLICATE_MANIFEST");
    }

    @Test
    void unknownShipmentIs404() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/shipments/S-404");
        ResponseEntity<ProblemReport> response = advice.notFound(new ShipmentNotFoundException("S-404"), request);
        assertThat(response.getStatusCode().value()).isEqualTo(404);
        ProblemReport body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.errorCode()).isEqualTo("SHIPMENT_NOT_FOUND");
        assertThat(body.detail()).isEqualTo("No shipment exists for shipmentRef S-404");
        assertThat(body.path()).isEqualTo("/shipments/S-404");
        assertThat(body.occurredAt()).isEqualTo(now);
        assertThat(body.violations()).isEmpty();
        System.out.println("ShipmentNotFoundException -> 404 SHIPMENT_NOT_FOUND on /shipments/S-404");
    }

    @Test
    void unknownPathIs404RequestRejected() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/nope");
        NoResourceFoundException ex = new NoResourceFoundException(HttpMethod.GET, "nope");
        ResponseEntity<ProblemReport> response = advice.rejected(ex, request);
        assertThat(response.getStatusCode().value()).isEqualTo(404);
        ProblemReport body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.errorCode()).isEqualTo("REQUEST_REJECTED");
        assertThat(body.detail()).isEqualTo(ex.getMessage());
        assertThat(body.path()).isEqualTo("/nope");
        assertThat(body.occurredAt()).isEqualTo(now);
        System.out.println("NoResourceFoundException -> 404 REQUEST_REJECTED");
    }

    @Test
    void wrongMethodIs405RequestRejected() {
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/dispatch/manifests");
        HttpRequestMethodNotSupportedException ex = new HttpRequestMethodNotSupportedException("DELETE");
        ResponseEntity<ProblemReport> response = advice.rejected(ex, request);
        assertThat(response.getStatusCode().value()).isEqualTo(405);
        ProblemReport body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.errorCode()).isEqualTo("REQUEST_REJECTED");
        assertThat(body.detail()).isEqualTo(ex.getMessage());
        assertThat(body.path()).isEqualTo("/dispatch/manifests");
        assertThat(body.occurredAt()).isEqualTo(now);
        System.out.println("HttpRequestMethodNotSupportedException -> 405 REQUEST_REJECTED");
    }

    @Test
    void wrongMediaTypeIs415RequestRejected() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/dispatch/manifests");
        HttpMediaTypeNotSupportedException ex = new HttpMediaTypeNotSupportedException(MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON));
        ResponseEntity<ProblemReport> response = advice.rejected(ex, request);
        assertThat(response.getStatusCode().value()).isEqualTo(415);
        ProblemReport body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.errorCode()).isEqualTo("REQUEST_REJECTED");
        assertThat(body.detail()).isEqualTo(ex.getMessage());
        assertThat(body.path()).isEqualTo("/dispatch/manifests");
        assertThat(body.occurredAt()).isEqualTo(now);
        System.out.println("HttpMediaTypeNotSupportedException -> 415 REQUEST_REJECTED");
    }

    @Test
    void unexpectedFailureIs500AndDoesNotLeakTheMessage() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/shipments/S-1");
        RuntimeException ex = new RuntimeException("jdbc password=hunter2 refused");
        ResponseEntity<ProblemReport> response = advice.unexpected(ex, request);
        assertThat(response.getStatusCode().value()).isEqualTo(500);
        ProblemReport body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.errorCode()).isEqualTo("INTERNAL_ERROR");
        assertThat(body.detail()).isEqualTo("Unexpected server error");
        assertThat(body.detail()).doesNotContain("hunter2");
        assertThat(body.path()).isEqualTo("/shipments/S-1");
        assertThat(body.occurredAt()).isEqualTo(now);
        assertThat(body.violations()).isEmpty();
        System.out.println("RuntimeException -> 500 INTERNAL_ERROR with a generic detail (message not leaked)");
    }

    @Test
    void emptyViolationsAreOmittedFromTheJson() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/dispatch/manifests");
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        JsonNode withoutViolations = mapper.valueToTree(advice.duplicate(new DuplicateManifestException("M-1"), request).getBody());
        JsonNode withViolations = mapper.valueToTree(advice.invalid(new ManifestValidationException(List.of("parcels: must not be empty")), request).getBody());
        assertThat(withoutViolations.has("violations")).isFalse();
        assertThat(withoutViolations.get("errorCode").asText()).isEqualTo("DUPLICATE_MANIFEST");
        assertThat(withViolations.has("violations")).isTrue();
        assertThat(withViolations.get("violations")).hasSize(1);
        System.out.println("JSON omits \"violations\" when empty and includes it when there are some");
    }
}