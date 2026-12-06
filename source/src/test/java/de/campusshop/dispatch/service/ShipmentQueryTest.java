package de.campusshop.dispatch.service;

import de.campusshop.dispatch.dto.ShipmentSummary;
import de.campusshop.dispatch.exception.ShipmentNotFoundException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link ShipmentQueryService} with a <b>mocked</b> repository and archive and the
 * real (pure) {@link ManifestMapper}. Cover find, list, manifest and the delete policy.
 */
@ExtendWith(MockitoExtension.class)
class ShipmentQueryTest {

    @Mock
    private ShipmentRepository shipments;
    @Mock
    private ManifestArchive archive;

    private ShipmentQueryService service;
    private ShipmentItem item;

    @BeforeEach
    void setUp() {
        service = new ShipmentQueryService(shipments, archive, new ManifestMapper());
        item = new ShipmentItem("S-1", "M-1", "C-1", LocalDate.of(2026, 12, 10), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 2, new BigDecimal("17.45"), "manifests/C-1/S-1.json");
    }

    @Test
    void findReturnsSummary() {
        when(shipments.get("S-1")).thenReturn(Optional.of(item));
        ShipmentSummary summary = service.find("S-1");
        assertThat(summary).isEqualTo(new ShipmentSummary("S-1", "M-1", "C-1", LocalDate.of(2026, 12, 10), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 2, new BigDecimal("17.45"), "manifests/C-1/S-1.json"));
        System.out.println("Found shipment S-1 (manifest M-1, 2 parcels, total charge 17.45)");
    }

    @Test
    void findReturnsNotFound() {
        when(shipments.get("S-404")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.find("S-404"))
                .isInstanceOf(ShipmentNotFoundException.class)
                .hasMessageContaining("S-404");
        System.out.println("Unknown shipment S-404 -> ShipmentNotFoundException");
    }

    @Test
    void listByCarrierKeepsOrder() {
        ShipmentItem older = new ShipmentItem("S-OLD", "M-OLD", "C-1", LocalDate.of(2026, 12, 1), Instant.parse("2026-11-20T08:00:00Z"), ShipmentState.REGISTERED, 1, new BigDecimal("8.25"), "manifests/C-1/S-OLD.json");
        // the repository answers oldest dispatchDate first; the service must not reorder
        when(shipments.listByCarrier("C-1")).thenReturn(List.of(older, item));
        List<ShipmentSummary> result = service.listByCarrier("C-1");
        assertThat(result).extracting(ShipmentSummary::shipmentRef).containsExactly("S-OLD", "S-1");
        assertThat(result).extracting(ShipmentSummary::dispatchDate).containsExactly(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 10));
        System.out.println("Carrier C-1 lists S-OLD (2026-12-01) before S-1 (2026-12-10)");
    }

    @Test
    void listByCarrierWithoutShipments() {
        when(shipments.listByCarrier("C-none")).thenReturn(List.of());
        assertThat(service.listByCarrier("C-none")).isEmpty();
        System.out.println("Carrier C-none has no shipments -> empty list");
    }

    @Test
    void manifestReturnsBytes() {
        byte[] stored = "{\"manifestNo\":\"M-1\"}".getBytes(StandardCharsets.UTF_8);
        when(shipments.get("S-1")).thenReturn(Optional.of(item));
        when(archive.fetch("manifests/C-1/S-1.json")).thenReturn(Optional.of(stored));
        byte[] result = service.manifest("S-1");
        assertThat(result).isEqualTo(stored);
        System.out.println("Fetched archived manifest of S-1 (" + result.length + " bytes) via key " + item.manifestKey());
    }

    @Test
    void manifestUnknownShipmentNotFound() {
        when(shipments.get("S-404")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.manifest("S-404")).isInstanceOf(ShipmentNotFoundException.class);
        verifyNoInteractions(archive);
        System.out.println("Manifest of unknown shipment S-404 -> not found, archive never asked");
    }

    @Test
    void manifestMissingFromArchive() {
        when(shipments.get("S-1")).thenReturn(Optional.of(item));
        when(archive.fetch("manifests/C-1/S-1.json")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.manifest("S-1")).isInstanceOf(ShipmentNotFoundException.class);
        System.out.println("S-1 is indexed but its manifest is missing in the archive -> not found");
    }


    @Test
    void deleteRemovesItemAndArchivedManifest() {
        when(shipments.get("S-1")).thenReturn(Optional.of(item));
        service.delete("S-1");
        InOrder order = inOrder(shipments, archive);
        order.verify(shipments).remove("S-1");
        order.verify(archive).remove("manifests/C-1/S-1.json");
        System.out.println("Deleted S-1: item removed first, then archived manifest manifests/C-1/S-1.json");
    }

    @Test
    void deleteUnknownShipmentIsNotFound() {
        when(shipments.get("S-404")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.delete("S-404")).isInstanceOf(ShipmentNotFoundException.class);
        verify(shipments, never()).remove(any());
        verifyNoInteractions(archive);
        System.out.println("Delete of unknown S-404 -> not found, nothing removed");
    }

    @Test
    void deleteSucceedsArchiveRemoveFails() {
        when(shipments.get("S-1")).thenReturn(Optional.of(item));
        doThrow(new RuntimeException("s3 down")).when(archive).remove("manifests/C-1/S-1.json");
        // policy: the item is already gone, the S3 failure is only logged, the request still succeeds
        assertThatCode(() -> service.delete("S-1")).doesNotThrowAnyException();
        verify(shipments).remove("S-1");
        verify(archive).remove("manifests/C-1/S-1.json");
        System.out.println("S3 remove failed for S-1, but delete still succeeded (failure is logged)");
    }
}