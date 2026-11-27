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

    @Autowired
    private MockMvc mvc;

    private static String uniqueId(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** A valid manifest with two parcels (TRF-1 and TRF-4 are in the simulated catalog). */
    private static String manifestJson(String manifestNo, String carrierId, String dispatchDate) {
        return """
                {
                  "manifestNo": "%s",
                  "carrier": { "carrierId": "%s", "name": "Campus Couriers", "contactEmail": "ops@campus-couriers.example" },
                  "dispatchDate": "%s",
                  "originWarehouse": "EDI-01",
                  "parcels": [
                    { "tariffCode": "TRF-1", "weightKg": 2.5 },
                    { "tariffCode": "TRF-4", "weightKg": 2 }
                  ],
                  "carrierInternalNotes": "must be preserved in the archived manifest"
                }
                """.formatted(manifestNo, carrierId, dispatchDate);
    }

    private ResultActions postManifest(String body) throws Exception {
        return mvc.perform(post("/dispatch/manifests")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    /** Registers a manifest, expects 201 and returns the response body. */
    private String register(String body) throws Exception {
        return postManifest(body)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private void assertRejected(String body, String expectedViolationPrefix) throws Exception {
        postManifest(body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.path").value("/dispatch/manifests"))
                .andExpect(jsonPath("$.violations", hasItem(startsWith(expectedViolationPrefix))));
    }

    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void registerReadListAndDelete() throws Exception {
        // TODO: POST /dispatch/manifests (201), then GET /shipments/{ref}, GET /shipments/{ref}/manifest,
        //       GET /carriers/{carrierId}/shipments and DELETE /shipments/{ref}; finally expect 404
        String carrierId = uniqueId("CARR");
        String laterManifest = manifestJson(uniqueId("M"), carrierId, "2026-11-21");
        String earlierManifest = manifestJson(uniqueId("M"), carrierId, "2026-11-19");

        // POST -> 201 with the priced record
        String created = register(laterManifest);
        String laterRef = JsonPath.read(created, "$.shipmentRef");
        assertThat(laterRef).isNotBlank();
        assertThat((String) JsonPath.read(created, "$.carrierId")).isEqualTo(carrierId);
        assertThat((String) JsonPath.read(created, "$.state")).isEqualTo("REGISTERED");
        assertThat((Integer) JsonPath.read(created, "$.parcelCount")).isEqualTo(2);
        assertThat((String) JsonPath.read(created, "$.parcels[0].rating")).isEqualTo("RATED");
        assertThat((String) JsonPath.read(created, "$.manifestKey"))
                .isEqualTo("manifests/" + carrierId + "/" + laterRef + ".json");

        // a second shipment for the same carrier, with an EARLIER dispatch date, to check ordering
        String earlierRef = JsonPath.read(register(earlierManifest), "$.shipmentRef");

        // GET /shipments/{ref} -> the indexed summary
        mvc.perform(get("/shipments/{ref}", laterRef))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shipmentRef").value(laterRef))
                .andExpect(jsonPath("$.carrierId").value(carrierId))
                .andExpect(jsonPath("$.dispatchDate").value("2026-11-21"))
                .andExpect(jsonPath("$.parcelCount").value(2))
                .andExpect(jsonPath("$.parcels").doesNotExist());

        // GET /shipments/{ref}/manifest -> exactly the bytes that were sent, unknown fields included
        mvc.perform(get("/shipments/{ref}/manifest", laterRef))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().bytes(laterManifest.getBytes(StandardCharsets.UTF_8)));

        // GET /carriers/{carrierId}/shipments -> both, oldest dispatchDate first
        mvc.perform(get("/carriers/{carrierId}/shipments", carrierId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].shipmentRef").value(earlierRef))
                .andExpect(jsonPath("$[1].shipmentRef").value(laterRef));

        // DELETE -> 204 (the controller's documented status), then the shipment is gone
        mvc.perform(delete("/shipments/{ref}", laterRef)).andExpect(status().isNoContent());

        mvc.perform(get("/shipments/{ref}", laterRef))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));
        mvc.perform(get("/shipments/{ref}/manifest", laterRef))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));
        mvc.perform(delete("/shipments/{ref}", laterRef)).andExpect(status().isNotFound());

        // the other shipment is untouched
        mvc.perform(get("/carriers/{carrierId}/shipments", carrierId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].shipmentRef").value(earlierRef));
    }

    @Test
    void invalidManifestsAreRejected() throws Exception {
        // TODO: missing carrier.carrierId, invalid contactEmail, empty parcels, weightKg <= 0 -> 400
        String manifestNo = uniqueId("M");
        assertRejected("""
                {
                  "manifestNo": "%s",
                  "carrier": { "name": "Campus Couriers", "contactEmail": "ops@campus-couriers.example" },
                  "dispatchDate": "2026-11-20",
                  "parcels": [ { "tariffCode": "TRF-1", "weightKg": 2.5 } ]
                }
                """.formatted(manifestNo), "carrier.carrierId");
        assertRejected("""
                {
                  "manifestNo": "%s",
                  "carrier": { "carrierId": "CARR-1", "contactEmail": "not-an-email" },
                  "dispatchDate": "2026-11-20",
                  "parcels": [ { "tariffCode": "TRF-1", "weightKg": 2.5 } ]
                }
                """.formatted(manifestNo), "carrier.contactEmail");
        assertRejected("""
                {
                  "manifestNo": "%s",
                  "carrier": { "carrierId": "CARR-1", "contactEmail": "ops@campus-couriers.example" },
                  "dispatchDate": "2026-11-20",
                  "parcels": []
                }
                """.formatted(manifestNo), "parcels");
        for (String weight : new String[]{"0", "-1.5"}) {
            assertRejected("""
                    {
                      "manifestNo": "%s",
                      "carrier": { "carrierId": "CARR-1", "contactEmail": "ops@campus-couriers.example" },
                      "dispatchDate": "2026-11-20",
                      "parcels": [ { "tariffCode": "TRF-1", "weightKg": %s } ]
                    }
                    """.formatted(manifestNo, weight), "parcels[0].weightKg");
        }
        postManifest(manifestJson(manifestNo, "CARR-1", "2026-11-20")).andExpect(status().isCreated());
    }

    @Test
    void duplicateManifestIsAConflict() throws Exception {
        // TODO: register the same manifestNo twice -> 409 DUPLICATE_MANIFEST
            String carrierId = uniqueId("CARR");
            String manifestNo = uniqueId("M");
            String body = manifestJson(manifestNo, carrierId, "2026-11-20");

            register(body);

            postManifest(body)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode").value("DUPLICATE_MANIFEST"))
                    .andExpect(jsonPath("$.path").value("/dispatch/manifests"));

            // the second attempt wrote nothing
            mvc.perform(get("/carriers/{carrierId}/shipments", carrierId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(1)));
    }
}
