package de.campusshop.dispatch.mapper;

import de.campusshop.dispatch.dto.ParcelCharge;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.dto.ShipmentSummary;
import de.campusshop.dispatch.dto.TariffResponse;
import de.campusshop.dispatch.model.*;
import de.campusshop.dispatch.service.ChargeCalculator;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;

public class ManifestMapperTest {
    private final ManifestMapper mapper = new ManifestMapper();
    private static final TariffResponse tariffResponseTest = new TariffResponse("TRF-1","Standard", BigDecimal.valueOf(4.5), BigDecimal.valueOf(1.5), BigDecimal.valueOf(2), 2);
    private static final Tariff tariffTest = new Tariff("TRF-1","Standard", BigDecimal.valueOf(4.5), BigDecimal.valueOf(1.5), BigDecimal.valueOf(2));
    private static final RatedParcel ratedParcelTest = new RatedParcel(1, "TRF-1", BigDecimal.ONE, tariffTest, BigDecimal.valueOf(18));
    private static final List<RatedParcel> ratedParcelListTest = new ArrayList<>(List.of(ratedParcelTest));
    private static final ParcelCharge parcelChargeTest = new ParcelCharge(1,"TRF-1", "Standard", BigDecimal.ONE, tariffTest.baseFee(),tariffTest.pricePerKg(),tariffTest.fuelSurchargeRate(), BigDecimal.valueOf(18), Rating.RATED);
    private static final List<ParcelCharge> parcelChargeListTest = new ArrayList<>(List.of(parcelChargeTest));
    private static final ShipmentItem shipmentItemTest = new ShipmentItem("REF-1","MNF-1","CID-1", LocalDate.of(2026,6,12), Instant.now(), ShipmentState.REGISTERED, 1, BigDecimal.valueOf(10),"MFTKEY-1");
    private static final ShipmentRecord shipmentRecordTest = new ShipmentRecord("REF-1","MNF-1","CID-1", LocalDate.of(2026,6,12), Instant.now(), ShipmentState.REGISTERED, 1, BigDecimal.valueOf(10),"MFTKEY-1", parcelChargeListTest);
    private static final ShipmentSummary shipmentSummaryTest = new ShipmentSummary("REF-1","MNF-1","CID-1", LocalDate.of(2026,6,12), Instant.now(), ShipmentState.REGISTERED, 1, BigDecimal.valueOf(10),"MFTKEY-1");

    @Test
    void toTarrifTest(){
        Tariff test = mapper.toTariff(tariffResponseTest);
        assertThat(test.code()).isEqualTo(tariffTest.code());
        assertThat(test.serviceName()).isEqualTo(tariffTest.serviceName());
        assertThat(test.baseFee()).isEqualTo(tariffTest.baseFee());
        assertThat(test.pricePerKg()).isEqualTo(tariffTest.pricePerKg());
        assertThat(test.fuelSurchargeRate()).isEqualTo(tariffTest.fuelSurchargeRate());
    }

    @Test
    void toParcelChargeTest(){
        ParcelCharge test = mapper.toParcelCharge(ratedParcelTest);
        assertThat(test.parcelNo()).isEqualTo(parcelChargeTest.parcelNo());
        assertThat(test.tariffCode()).isEqualTo(parcelChargeTest.tariffCode());
        assertThat(test.serviceName()).isEqualTo(parcelChargeTest.serviceName());
        assertThat(test.weightKg()).isEqualTo(parcelChargeTest.weightKg());
        assertThat(test.baseFee()).isEqualTo(parcelChargeTest.baseFee());
        assertThat(test.pricePerKg()).isEqualTo(parcelChargeTest.pricePerKg());
        assertThat(test.fuelSurchargeRate()).isEqualTo(parcelChargeTest.fuelSurchargeRate());
        assertThat(test.charge()).isEqualTo(parcelChargeTest.charge());
        assertThat(test.rating()).isEqualTo(parcelChargeTest.rating());
    }

    @Test
    void toRecordTest(){
        ShipmentRecord test = mapper.toRecord(shipmentItemTest, ratedParcelListTest);
        assertThat(test.shipmentRef()).isEqualTo(shipmentItemTest.shipmentRef());
        assertThat(test.manifestNo()).isEqualTo(shipmentItemTest.manifestNo());
        assertThat(test.carrierId()).isEqualTo(shipmentItemTest.carrierId());
        assertThat(test.dispatchDate()).isEqualTo(shipmentItemTest.dispatchDate());
        assertThat(test.registeredAt()).isEqualTo(shipmentItemTest.registeredAt());
        assertThat(test.state()).isEqualTo(shipmentItemTest.state());
        assertThat(test.parcelCount()).isEqualTo(shipmentItemTest.parcelCount());
        assertThat(test.totalCharge()).isEqualTo(shipmentItemTest.totalCharge());
        assertThat(test.manifestKey()).isEqualTo(shipmentItemTest.manifestKey());
        assertThat(test.parcels().size()).isEqualTo(ratedParcelListTest.size());
        assertThat(test.parcels().get(0)).isEqualTo(parcelChargeTest);
    }

    @Test
    void toSummaryTest(){
        ShipmentSummary test = mapper.toSummary(shipmentItemTest);
        assertThat(test.shipmentRef()).isEqualTo(shipmentItemTest.shipmentRef());
        assertThat(test.manifestNo()).isEqualTo(shipmentItemTest.manifestNo());
        assertThat(test.carrierId()).isEqualTo(shipmentItemTest.carrierId());
        assertThat(test.dispatchDate()).isEqualTo(shipmentItemTest.dispatchDate());
        assertThat(test.registeredAt()).isEqualTo(shipmentItemTest.registeredAt());
        assertThat(test.state()).isEqualTo(shipmentItemTest.state());
        assertThat(test.parcelCount()).isEqualTo(shipmentItemTest.parcelCount());
        assertThat(test.totalCharge()).isEqualTo(shipmentItemTest.totalCharge());
        assertThat(test.manifestKey()).isEqualTo(shipmentItemTest.manifestKey());
    }
}
