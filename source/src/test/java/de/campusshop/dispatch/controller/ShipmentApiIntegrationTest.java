package de.campusshop.dispatch.controller;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Drives the whole API in-process with the {@code inmemory} profile (in-memory S3 and DynamoDB
 * replacements) and simulated tariffs, so no Docker is needed.
 */
@SpringBootTest(properties = "tariff-service.mode=simulation")
@ActiveProfiles("inmemory")
@AutoConfigureMockMvc
class ShipmentApiIntegrationTest {

    private static final String validCarrier = "{ \"carrierId\": \"C-1\", \"name\": \"Test Carrier\", \"contactEmail\": \"ops@carrier.test\" }";
    private static final String validParcel = "[ { \"tariffCode\": \"TRF-1\", \"weightKg\": 1 } ]";

    @Autowired
    private MockMvc mvc;

    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void registerReadListAndDelete() throws Exception {
        // TODO: POST /dispatch/manifests (201), then GET /shipments/{ref}, GET /shipments/{ref}/manifest,
        //       GET /carriers/{carrierId}/shipments and DELETE /shipments/{ref}; finally expect 404
        String manifestNo = "M-" + UUID.randomUUID();
        String carrierId = "C-" + UUID.randomUUID();
        String manifest =
                """
                {"manifestNo": "%s",
                  "carrier": { "carrierId": "%s", "name": "Test Carrier", "contactEmail": "ops@carrier.test" },
                  "dispatchDate": "2026-12-10",
                  "originWarehouse": "EDI-01",
                  "parcels": [ { "tariffCode": "TRF-1", "weightKg": 2.5 } ]}
                """.formatted(manifestNo, carrierId);

        // register: (4.50 + 1.20 * 2.5) * 1.10 = 8.25
        MvcResult created = mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(manifest))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.manifestNo").value(manifestNo))
                .andExpect(jsonPath("$.totalCharge").value(8.25))
                .andReturn();
        String ref = JsonPath.read(created.getResponse().getContentAsString(), "$.shipmentRef");
        System.out.println("Registered manifest " + manifestNo + " as shipment " + ref + " (total charge 8.25)");

        // read the shipment
        mvc.perform(get("/shipments/{ref}", ref))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.manifestNo").value(manifestNo));
        System.out.println("Found shipment " + ref);

        // read the archived manifest: exactly what was sent
        byte[] archived = mvc.perform(get("/shipments/{ref}/manifest", ref))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(archived).isEqualTo(manifest.getBytes(StandardCharsets.UTF_8));
        System.out.println("Found archived manifest (" + archived.length + " bytes, identical to what was sent)");

        // list by carrier
        mvc.perform(get("/carriers/{carrierId}/shipments", carrierId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
        System.out.println("Carrier " + carrierId + " lists 1 shipment");

        // delete, then it is gone
        mvc.perform(delete("/shipments/{ref}", ref)).andExpect(status().isNoContent());
        System.out.println("Deleted shipment " + ref);
        mvc.perform(get("/shipments/{ref}", ref)).andExpect(status().isNotFound());
        System.out.println("Shipment " + ref);
        mvc.perform(get("/shipments/{ref}/manifest", ref)).andExpect(status().isNotFound());
        System.out.println("Archived manifest of " + ref);
    }

    @Test
    void invalidManifestsAreRejected() throws Exception {
        // TODO: missing carrier.carrierId, invalid contactEmail, empty parcels, weightKg <= 0 -> 400
        String template =
                """
                {"manifestNo": "%s",
                  "carrier": %s,
                  "dispatchDate": "2026-12-10",
                  "originWarehouse": "EDI-01",
                  "parcels": %s}
                """;
        String goodCarrier = "{ \"carrierId\": \"C-1\", \"name\": \"Test Carrier\", \"contactEmail\": \"ops@carrier.test\" }";
        String goodParcels = "[ { \"tariffCode\": \"TRF-1\", \"weightKg\": 2.5 } ]";

        // missing carrier.carrierId
        String missingCarrierId = template.formatted("M-" + UUID.randomUUID(), "{ \"name\": \"Test Carrier\", \"contactEmail\": \"ops@carrier.test\" }", goodParcels);
        mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(missingCarrierId))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        System.out.println("Rejected with 400 VALIDATION_FAILED: missing carrier.carrierId");

        // invalid contactEmail
        String badEmail = template.formatted("M-" + UUID.randomUUID(), "{ \"carrierId\": \"C-1\", \"contactEmail\": \"not-an-email\" }", goodParcels);
        mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(badEmail))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        System.out.println("Rejected with 400 VALIDATION_FAILED: invalid contactEmail");

        // empty parcels
        String noParcels = template.formatted("M-" + UUID.randomUUID(), goodCarrier, "[]");
        mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(noParcels))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        System.out.println("Rejected with 400 VALIDATION_FAILED: empty parcels");

        // weightKg = 0
        String zeroWeight = template.formatted("M-" + UUID.randomUUID(), goodCarrier, "[ { \"tariffCode\": \"TRF-1\", \"weightKg\": 0 } ]");
        mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(zeroWeight))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        System.out.println("Rejected with 400 VALIDATION_FAILED: weightKg = 0");

        // weightKg < 0
        String negativeWeight = template.formatted("M-" + UUID.randomUUID(), goodCarrier, "[ { \"tariffCode\": \"TRF-1\", \"weightKg\": -1.5 } ]");
        mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(negativeWeight))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        System.out.println("Rejected with 400 VALIDATION_FAILED: weightKg < 0");
    }

    @Test
    void duplicateManifestIsAConflict() throws Exception {
        // TODO: register the same manifestNo twice -> 409 DUPLICATE_MANIFEST
        String manifest =
                """
                {"manifestNo": "%s",
                  "carrier": { "carrierId": "%s", "name": "Test Carrier", "contactEmail": "ops@carrier.test" },
                  "dispatchDate": "2026-12-10",
                  "originWarehouse": "EDI-01",
                  "parcels": [ { "tariffCode": "TRF-1", "weightKg": 2.5 } ]}
                """.formatted("M-" + UUID.randomUUID(), "C-" + UUID.randomUUID());

        mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(manifest))
                .andExpect(status().isCreated());
        System.out.println("First registration accepted (201)");

        mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(manifest))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_MANIFEST"));
        System.out.println("Second registration of the same manifestNo rejected (409 DUPLICATE_MANIFEST)");
    }
}
