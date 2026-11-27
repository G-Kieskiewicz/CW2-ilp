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
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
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

    private ShipmentRegistrationService service;

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:15:00Z"), ZoneOffset.UTC);

    private static final Instant NOW = Instant.parse("2026-11-20T09:15:00Z");

    private static final CarrierDto CARRIER = new CarrierDto("ACME", "Acme Logistics", "ops@acme.test");
    private static final LocalDate DISPATCH_DATE = LocalDate.of(2026, 11, 19);
    private static final byte[] RAW = "{\"manifestNo\":\"M-1\"}".getBytes(StandardCharsets.UTF_8);

    // 4.50 + 1.20 * 2.5 = 7.50; * 1.10 = 8.25 (exact, so no rounding involved)
    private static final Tariff STANDARD =
            new Tariff("TRF-1", "Standard", new BigDecimal("4.50"), new BigDecimal("1.20"), new BigDecimal("0.10"));
    // 3.10 + 0.85 * 2 = 4.80; * 1.05 = 5.04 (exact)
    private static final Tariff ECONOMY =
            new Tariff("TRF-4", "Economy", new BigDecimal("3.10"), new BigDecimal("0.85"), new BigDecimal("0.05"));

    private static DispatchManifest manifest(String manifestNo, ParcelDto... parcels) {
        return new DispatchManifest(manifestNo, CARRIER, DISPATCH_DATE, "HAM-1", List.of(parcels));
    }

    private static ParcelDto parcel(String tariffCode, String weightKg) {
        return new ParcelDto(tariffCode, new BigDecimal(weightKg));
    }

    @BeforeEach
    void setUp() {
        service = new ShipmentRegistrationService(shipments, archive, tariffClient, new ChargeCalculator(),
                new ManifestMapper(), clock);
    }

    @Test
    void registersArchivesAndIndexesAShipment() {
        // TODO: stub tariffClient.findTariff(...), call register(...), assert the charges, the total and
        //       that archive.archive(...) and shipments.put(...) were called
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(STANDARD));
        when(tariffClient.findTariff("TRF-4")).thenReturn(Optional.of(ECONOMY));

        ShipmentRecord result = service.register(
                manifest("M-1", parcel("TRF-1", "2.5"), parcel("TRF-4", "2")), RAW);

        // response
        assertThat(result.manifestNo()).isEqualTo("M-1");
        assertThat(result.carrierId()).isEqualTo("ACME");
        assertThat(result.dispatchDate()).isEqualTo(DISPATCH_DATE);
        assertThat(result.registeredAt()).isEqualTo(NOW);
        assertThat(result.state()).isEqualTo(ShipmentState.REGISTERED);
        assertThat(result.parcelCount()).isEqualTo(2);
        assertThat(result.totalCharge()).isEqualByComparingTo("13.29");
        assertThat(result.shipmentRef()).isNotBlank();
        assertThat(result.manifestKey()).isEqualTo("manifests/ACME/" + result.shipmentRef() + ".json");

        assertThat(result.parcels()).hasSize(2);
        ParcelCharge first = result.parcels().get(0);
        assertThat(first.parcelNo()).isEqualTo(1);
        assertThat(first.tariffCode()).isEqualTo("TRF-1");
        assertThat(first.serviceName()).isEqualTo("Standard");
        assertThat(first.weightKg()).isEqualByComparingTo("2.5");
        assertThat(first.baseFee()).isEqualByComparingTo("4.50");
        assertThat(first.pricePerKg()).isEqualByComparingTo("1.20");
        assertThat(first.fuelSurchargeRate()).isEqualByComparingTo("0.10");
        assertThat(first.charge()).isEqualByComparingTo("8.25");
        assertThat(first.rating()).isEqualTo(Rating.RATED);

        ParcelCharge second = result.parcels().get(1);
        assertThat(second.parcelNo()).isEqualTo(2);
        assertThat(second.tariffCode()).isEqualTo("TRF-4");
        assertThat(second.charge()).isEqualByComparingTo("5.04");
        assertThat(second.rating()).isEqualTo(Rating.RATED);

        // S3: the raw body, byte for byte, under the key that the response reports
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<byte[]> bytesCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(archive).archive(keyCaptor.capture(), bytesCaptor.capture());
        assertThat(keyCaptor.getValue()).isEqualTo(result.manifestKey());
        assertThat(bytesCaptor.getValue()).isEqualTo(RAW);

        // DynamoDB: the stored item matches the response
        ArgumentCaptor<ShipmentItem> itemCaptor = ArgumentCaptor.forClass(ShipmentItem.class);
        verify(shipments).put(itemCaptor.capture());
        ShipmentItem stored = itemCaptor.getValue();
        assertThat(stored.shipmentRef()).isEqualTo(result.shipmentRef());
        assertThat(stored.manifestNo()).isEqualTo("M-1");
        assertThat(stored.carrierId()).isEqualTo("ACME");
        assertThat(stored.dispatchDate()).isEqualTo(DISPATCH_DATE);
        assertThat(stored.registeredAt()).isEqualTo(NOW);
        assertThat(stored.state()).isEqualTo(ShipmentState.REGISTERED);
        assertThat(stored.parcelCount()).isEqualTo(2);
        assertThat(stored.totalCharge()).isEqualByComparingTo("13.29");
        assertThat(stored.manifestKey()).isEqualTo(result.manifestKey());

        // archive first, index second, and nothing is cleaned up on success
        InOrder order = inOrder(archive, shipments);
        order.verify(archive).archive(any(), any());
        order.verify(shipments).put(any(ShipmentItem.class));
        verify(archive, never()).remove(any());
    }

    @Test
    void unknownTariffLeavesTheParcelUnrated() {
        // TODO: make tariffClient.findTariff(...) return Optional.empty() for one parcel and assert it is
        //       UNRATED, still counted in parcelCount and left out of totalCharge
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(STANDARD));
        when(tariffClient.findTariff("TRF-999")).thenReturn(Optional.empty());

        ShipmentRecord result = service.register(
                manifest("M-2", parcel("TRF-1", "2.5"), parcel("TRF-999", "4")), RAW);

        assertThat(result.parcelCount()).isEqualTo(2);
        assertThat(result.totalCharge()).isEqualByComparingTo("8.25");
        assertThat(result.parcels()).hasSize(2);

        ParcelCharge rated = result.parcels().get(0);
        assertThat(rated.rating()).isEqualTo(Rating.RATED);
        assertThat(rated.charge()).isEqualByComparingTo("8.25");

        ParcelCharge unrated = result.parcels().get(1);
        assertThat(unrated.parcelNo()).isEqualTo(2);
        assertThat(unrated.rating()).isEqualTo(Rating.UNRATED);
        assertThat(unrated.weightKg()).isEqualByComparingTo("4");
        assertThat(unrated.tariffCode()).isEqualTo("TRF-999");
        assertThat(unrated.serviceName()).isNull();
        assertThat(unrated.baseFee()).isNull();
        assertThat(unrated.pricePerKg()).isNull();
        assertThat(unrated.fuelSurchargeRate()).isNull();
        assertThat(unrated.charge()).isNull();

        // the shipment is still stored, with the same count and total
        ArgumentCaptor<ShipmentItem> itemCaptor = ArgumentCaptor.forClass(ShipmentItem.class);
        verify(shipments).put(itemCaptor.capture());
        assertThat(itemCaptor.getValue().parcelCount()).isEqualTo(2);
        assertThat(itemCaptor.getValue().totalCharge()).isEqualByComparingTo("8.25");
        verify(archive, never()).remove(any());
    }

    @Test
    void duplicateManifestIsRejectedBeforeAnythingIsWritten() {
        // TODO: stub shipments.manifestExists(...) = true, expect DuplicateManifestException and verify
        //       that nothing was archived or put
        when(shipments.manifestExists("M-DUP")).thenReturn(true);

        assertThatThrownBy(() -> service.register(manifest("M-DUP", parcel("TRF-1", "2.5")), RAW))
                .isInstanceOf(DuplicateManifestException.class)
                .hasMessageContaining("M-DUP");

        verifyNoInteractions(archive, tariffClient);
        verify(shipments, never()).put(any());
        verifyNoMoreInteractions(shipments);
    }

    @Test
    void failedIndexWriteRemovesTheArchivedManifest() {
        // TODO: make shipments.put(...) throw and verify archive.remove(...) with the archived key
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(STANDARD));
        RuntimeException dynamoDown = new RuntimeException("DynamoDB unavailable");
        doThrow(dynamoDown).when(shipments).put(any(ShipmentItem.class));

        assertThatThrownBy(() -> service.register(manifest("M-3", parcel("TRF-1", "2.5")), RAW))
                .isSameAs(dynamoDown);

        ArgumentCaptor<String> archivedKey = ArgumentCaptor.forClass(String.class);
        verify(archive).archive(archivedKey.capture(), any());
        verify(archive).remove(archivedKey.getValue());
        assertThat(archivedKey.getValue()).startsWith("manifests/ACME/").endsWith(".json");
    }
}
