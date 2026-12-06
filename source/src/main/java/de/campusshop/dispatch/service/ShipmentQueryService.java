package de.campusshop.dispatch.service;

import de.campusshop.dispatch.dto.ShipmentSummary;
import de.campusshop.dispatch.exception.ShipmentNotFoundException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Read and delete operations on registered shipments. Unknown shipments end in
 * {@code ShipmentNotFoundException} (404).

 * Deletion Policy
 * Deleting a shipment removes the DynamoDB item and the archived manifest in S3 and
 * answers 204. The item is removed first; if the S3 delete then fails, the failure is
 * logged with the shipmentRef and manifestKey and the request still succeeds.
 *
 * CW2 spec §2.1.
 */
@Service
public class ShipmentQueryService {

    private static final Logger log = LoggerFactory.getLogger(ShipmentQueryService.class);

    private final ShipmentRepository shipments;
    private final ManifestArchive archive;
    private final ManifestMapper mapper;

    public ShipmentQueryService(ShipmentRepository shipments, ManifestArchive archive, ManifestMapper mapper) {
        this.shipments = shipments;
        this.archive = archive;
        this.mapper = mapper;
    }

    public ShipmentSummary find(String shipmentRef) {
        ShipmentItem item = shipments.get(shipmentRef)
                .orElseThrow(() -> new ShipmentNotFoundException(shipmentRef));
        return mapper.toSummary(item);
    }

    /** Oldest dispatchDate first. */
    public List<ShipmentSummary> listByCarrier(String carrierId) {
        return shipments.listByCarrier(carrierId).stream().map(mapper::toSummary).toList();
    }

    /** The archived manifest bytes. */
    public byte[] manifest(String shipmentRef) {

        ShipmentItem item = shipments.get(shipmentRef).orElseThrow(() -> new ShipmentNotFoundException(shipmentRef));
        return archive.fetch(item.manifestKey()).orElseThrow(() -> new ShipmentNotFoundException(shipmentRef));

    }

    public void delete(String shipmentRef) {
        ShipmentItem item = shipments.get(shipmentRef).orElseThrow(() -> new ShipmentNotFoundException(shipmentRef));  // check the constructor
        shipments.remove(shipmentRef);
        try {
            archive.remove(item.manifestKey());
        }
        catch (RuntimeException e) {
            log.error("Shipment {} deleted but archived manifest {} could not be removed",
                    shipmentRef, item.manifestKey(), e);
        }
    }
}
