package de.campusshop.dispatch.controller;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    @Disabled("TODO: implement")
    void registerReadListAndDelete() {
        // TODO: POST /dispatch/manifests (201), then GET /shipments/{ref}, GET /shipments/{ref}/manifest,
        //       GET /carriers/{carrierId}/shipments and DELETE /shipments/{ref}; finally expect 404
    }

    @Test
    @Disabled("TODO: implement")
    void invalidManifestsAreRejected() {
        // TODO: missing carrier.carrierId, invalid contactEmail, empty parcels, weightKg <= 0 -> 400
    }

    @Test
    @Disabled("TODO: implement")
    void duplicateManifestIsAConflict() {
        // TODO: register the same manifestNo twice -> 409 DUPLICATE_MANIFEST
    }
}
