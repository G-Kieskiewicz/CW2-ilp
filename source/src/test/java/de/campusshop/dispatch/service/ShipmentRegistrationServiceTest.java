package de.campusshop.dispatch.service;

import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.*;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Rating;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.model.Tariff;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ManifestKeys;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link ShipmentRegistrationService} with <b>mocked</b> repository, archive and
 * tariff client. Cover the success path, the UNRATED path, the duplicate path and the clean-up when
 * the DynamoDB write fails. The mocks are wired for you below.a
 */
@ExtendWith(MockitoExtension.class)
class ShipmentRegistrationServiceTest {

    @Mock
    private ShipmentRepository shipments;
    @Mock
    private ManifestArchive archive;
    @Mock
    private TariffClient tariffClient;

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC);
    private ShipmentRegistrationService service;

    @BeforeEach
    void setUp() {
        // the calculator and the mapper are pure, so the real ones are used; only I/O is mocked
        service = new ShipmentRegistrationService(shipments, archive, tariffClient,
                new ChargeCalculator(), new ManifestMapper(), clock);
    }

    @Test
    void registersArchivesAndIndexesAShipment() {
        // TODO: stub tariffClient.findTariff(...), call register(...), assert the charges, the total and
        //       that archive.archive(...) and shipments.put(...) were called
        DispatchManifest manifest = new DispatchManifest("M-1", new CarrierDto("C-1", "Test Carrier", "ops@carrier.test"), LocalDate.of(2026, 12, 10), "EDI-01", List.of(new ParcelDto("TRF-1", new BigDecimal("2.5")), new ParcelDto("TRF-2", new BigDecimal("1"))));
        byte[] raw = "{\"manifestNo\":\"M-1\"}".getBytes(StandardCharsets.UTF_8);

        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(new Tariff("TRF-1", "Standard", new BigDecimal("4.50"), new BigDecimal("1.20"), new BigDecimal("0.10"))));
        when(tariffClient.findTariff("TRF-2")).thenReturn(Optional.of(new Tariff("TRF-2", "Express", new BigDecimal("6.00"), new BigDecimal("2.00"), new BigDecimal("0.15"))));

        ShipmentRecord record = service.register(manifest, raw);

        // the returned record
        assertThat(record.manifestNo()).isEqualTo("M-1");
        assertThat(record.carrierId()).isEqualTo("C-1");
        assertThat(record.dispatchDate()).isEqualTo(LocalDate.of(2026, 12, 10));
        assertThat(record.state()).isEqualTo(ShipmentState.REGISTERED);
        assertThat(record.registeredAt()).isEqualTo(Instant.parse("2026-12-01T10:00:00Z"));
        assertThat(record.parcelCount()).isEqualTo(2);
        assertThat(record.totalCharge()).isEqualByComparingTo("17.45");
        assertThat(record.manifestKey()).isEqualTo(ManifestKeys.keyFor("C-1", record.shipmentRef()));
        assertThat(record.parcels()).hasSize(2);
        assertThat(record.parcels().get(0).rating()).isEqualTo(Rating.RATED);
        assertThat(record.parcels().get(0).charge()).isEqualByComparingTo("8.25");
        assertThat(record.parcels().get(1).rating()).isEqualTo(Rating.RATED);
        assertThat(record.parcels().get(1).charge()).isEqualByComparingTo("9.20");

        // the raw bytes were archived first, then the item was indexed
        ArgumentCaptor<ShipmentItem> stored = ArgumentCaptor.forClass(ShipmentItem.class);
        InOrder order = inOrder(archive, shipments);
        order.verify(archive).archive(record.manifestKey(), raw);
        order.verify(shipments).put(stored.capture());

        assertThat(stored.getValue().shipmentRef()).isEqualTo(record.shipmentRef());
        assertThat(stored.getValue().manifestKey()).isEqualTo(record.manifestKey());
        assertThat(stored.getValue().totalCharge()).isEqualByComparingTo("17.45");
        System.out.println("Registered " + record.shipmentRef() + ": archived at " + record.manifestKey() + ", indexed, total charge " + record.totalCharge());
    }

    @Test
    void unknownTariffLeavesTheParcelUnrated() {
        // TODO: make tariffClient.findTariff(...) return Optional.empty() for one parcel and assert it is
        //       UNRATED, still counted in parcelCount and left out of totalCharge
        DispatchManifest manifest = new DispatchManifest("M-2", new CarrierDto("C-1", "Test Carrier", "ops@carrier.test"), LocalDate.of(2026, 12, 10), "EDI-01", List.of(new ParcelDto("TRF-1", new BigDecimal("2.5")), new ParcelDto("NOPE", new BigDecimal("4"))));
        byte[] raw = "{\"manifestNo\":\"M-2\"}".getBytes(StandardCharsets.UTF_8);

        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(new Tariff("TRF-1", "Standard", new BigDecimal("4.50"), new BigDecimal("1.20"), new BigDecimal("0.10"))));
        when(tariffClient.findTariff("NOPE")).thenReturn(Optional.empty());

        ShipmentRecord record = service.register(manifest, raw);

        assertThat(record.parcelCount()).isEqualTo(2);                       // unrated parcels still count
        assertThat(record.totalCharge()).isEqualByComparingTo("8.25");       // ... but add nothing to the total
        assertThat(record.parcels().get(0).rating()).isEqualTo(Rating.RATED);
        assertThat(record.parcels().get(1).rating()).isEqualTo(Rating.UNRATED);
        assertThat(record.parcels().get(1).charge()).isNull();
        assertThat(record.parcels().get(1).serviceName()).isNull();
        verify(shipments).put(any(ShipmentItem.class));                      // the shipment is still registered
        System.out.println("Parcel 2 (NOPE) left UNRATED, total charge " + record.totalCharge() + " covers parcel 1 only");
    }

    @Test
    void duplicateManifestIsRejectedBeforeAnythingIsWritten() {
        // TODO: stub shipments.manifestExists(...) = true, expect DuplicateManifestException and verify
        //       that nothing was archived or put
        DispatchManifest manifest = new DispatchManifest("M-3", new CarrierDto("C-1", "Test Carrier", "ops@carrier.test"), LocalDate.of(2026, 12, 10), "EDI-01", List.of(new ParcelDto("TRF-1", new BigDecimal("2.5"))));
        byte[] raw = "{\"manifestNo\":\"M-3\"}".getBytes(StandardCharsets.UTF_8);

        when(shipments.manifestExists("M-3")).thenReturn(true);

        assertThatThrownBy(() -> service.register(manifest, raw)).isInstanceOf(DuplicateManifestException.class).hasMessageContaining("M-3");

        verifyNoInteractions(archive, tariffClient);
        verify(shipments, never()).put(any());
        System.out.println("Duplicate M-3 rejected, nothing archived, priced or indexed");
    }

    @Test
    void failedIndexWriteRemovesTheArchivedManifest() {
        // TODO: make shipments.put(...) throw and verify archive.remove(...) with the archived key
        DispatchManifest manifest = new DispatchManifest("M-4", new CarrierDto("C-1", "Test Carrier", "ops@carrier.test"), LocalDate.of(2026, 12, 10), "EDI-01", List.of(new ParcelDto("TRF-1", new BigDecimal("2.5"))));
        byte[] raw = "{\"manifestNo\":\"M-4\"}".getBytes(StandardCharsets.UTF_8);

        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(new Tariff("TRF-1", "Standard", new BigDecimal("4.50"), new BigDecimal("1.20"), new BigDecimal("0.10"))));
        IllegalStateException failure = new IllegalStateException("dynamo down");
        doThrow(failure).when(shipments).put(any());

        // the original failure is rethrown unchanged
        assertThatThrownBy(() -> service.register(manifest, raw)).isSameAs(failure);

        // the shipmentRef (and so the key) is random, so read the key from the archive call
        ArgumentCaptor<String> archivedKey = ArgumentCaptor.forClass(String.class);
        verify(archive).archive(archivedKey.capture(), eq(raw));
        verify(archive).remove(archivedKey.getValue());
        System.out.println("Index write failed, archived manifest " + archivedKey.getValue() + " was removed again");
    }
}
