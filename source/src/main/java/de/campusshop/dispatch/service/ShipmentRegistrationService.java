package de.campusshop.dispatch.service;

import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.*;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.*;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ManifestKeys;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Registers a validated manifest. Dependencies are wired for you through constructor injection.
 * archive in S3, price every parcel, index in DynamoDB, and remove the archived object again if the
 * DynamoDB write fails.
 */
@Service
public class ShipmentRegistrationService {

    private static final Logger log = LoggerFactory.getLogger(ShipmentRegistrationService.class);

    private final ShipmentRepository shipments;
    private final ManifestArchive archive;
    private final TariffClient tariffClient;
    private final ChargeCalculator calculator;
    private final ManifestMapper mapper;
    private final Clock clock;

    public ShipmentRegistrationService(ShipmentRepository shipments, ManifestArchive archive, TariffClient tariffClient,
                                       ChargeCalculator calculator, ManifestMapper mapper, Clock clock) {
        this.shipments = shipments;
        this.archive = archive;
        this.tariffClient = tariffClient;
        this.calculator = calculator;
        this.mapper = mapper;
        this.clock = clock;
    }

    /**
     * @param manifest    the parsed and validated manifest
     * @param rawManifest the request body exactly as received; this is what goes to S3
     */
    public ShipmentRecord register(DispatchManifest manifest, byte[] rawManifest) {
        if (shipments.manifestExists(manifest.manifestNo())) {
            throw new DuplicateManifestException(manifest.manifestNo());
        }

        String shipmentRef = UUID.randomUUID().toString();
        String carrierId = manifest.carrier().carrierId();
        String manifestKey = ManifestKeys.keyFor(carrierId, shipmentRef);
        archive.archive(manifestKey, rawManifest);

        List<RatedParcel> ratedParcels = new ArrayList<>();
        ShipmentItem item;
        try {
            BigDecimal total = BigDecimal.ZERO;
            int parcelNo = 1;
            for (var parcel : manifest.parcels()) {
                Optional<Tariff> tariff = tariffClient.findTariff(parcel.tariffCode());
                if (tariff.isEmpty()) {
                    log.warn("Parcel {} of manifest {} left UNRATED (tariff {})", parcelNo, manifest.manifestNo(), parcel.tariffCode());
                    ratedParcels.add(new RatedParcel(parcelNo, parcel.tariffCode(), parcel.weightKg(), null, null));
                }
                else {
                    BigDecimal charge = calculator.charge(tariff.get(), parcel.weightKg());
                    ratedParcels.add(new RatedParcel(parcelNo, parcel.tariffCode(), parcel.weightKg(), tariff.get(), charge));
                    total = total.add(charge);
                }
                parcelNo++;
            }

            item = new ShipmentItem(shipmentRef, manifest.manifestNo(), carrierId,
                    manifest.dispatchDate(), Instant.now(clock), ShipmentState.REGISTERED,
                    manifest.parcels().size(), total, manifestKey);
            shipments.put(item);
        }
        catch (RuntimeException e) {
            log.error("Registration of manifest {} failed, removing archived manifest {}",
                    manifest.manifestNo(), manifestKey, e);
            try {
                archive.remove(manifestKey);
            }
            catch (RuntimeException cleanupFailure) {
                log.error("Could not delete orphaned manifest {}", manifestKey, cleanupFailure);
            }
            throw e;
        }
        log.info("Registered shipment {} for manifest {}", shipmentRef, manifest.manifestNo());
        return mapper.toRecord(item, ratedParcels);
    }
}
