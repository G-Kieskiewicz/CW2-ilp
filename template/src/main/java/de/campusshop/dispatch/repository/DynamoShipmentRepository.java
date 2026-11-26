package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import javax.print.DocFlavor;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * DynamoDB implementation of {@link ShipmentRepository}. The table and both GSIs are pre-created by
 * the environment; never create them here. Use {@code GetItem} and {@code Query} only — no
 * {@code Scan}.
 *
 * <ul>
 *   <li>partition key {@code shipmentRef};</li>
 *   <li>{@code manifest-index}: partition key {@code manifestNo} (duplicate check);</li>
 *   <li>{@code carrier-dispatch-index}: partition key {@code carrierId}, sort key {@code dispatchDate}.</li>
 * </ul>
 */
@Repository
@Profile("!inmemory")
public class DynamoShipmentRepository implements ShipmentRepository {

    static final String MANIFEST_INDEX = "manifest-index";
    static final String CARRIER_DISPATCH_INDEX = "carrier-dispatch-index";

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoShipmentRepository(DynamoDbClient dynamo, DispatchProperties properties) {
        this.dynamo = dynamo;
        this.table = properties.shipments().table();
    }

    @Override
    public void put(ShipmentItem item) {
        dynamo.putItem(PutItemRequest.builder().tableName(table).item(toItemMap(item)).build());
    }

    private Map<String, AttributeValue> toItemMap (ShipmentItem item) {
        Map<String, AttributeValue> itemMap = new HashMap<>();
        itemMap.put("shipmentRef",AttributeValue.builder().s(item.shipmentRef()).build());
        itemMap.put("manifestNo",AttributeValue.builder().s(item.manifestNo()).build());
        itemMap.put("carrierId",AttributeValue.builder().s(item.carrierId()).build());
        itemMap.put("dispatchDate",AttributeValue.builder().s(item.dispatchDate().toString()).build());
        itemMap.put("registeredAt",AttributeValue.builder().s(item.registeredAt().toString()).build());
        itemMap.put("state",AttributeValue.builder().s(item.state().toString()).build());
        itemMap.put("parcelCount",AttributeValue.builder().n(String.valueOf(item.parcelCount())).build());
        itemMap.put("totalCharge",AttributeValue.builder().n(item.totalCharge().toPlainString()).build());
        itemMap.put("manifestKey",AttributeValue.builder().s(item.manifestKey()).build());
        return itemMap;
    }

    @Override
    public Optional<ShipmentItem> get(String shipmentRef) {
        Map<String, AttributeValue> itemMap = dynamo.getItem(GetItemRequest.builder().tableName(table).
                key(Map.of("shipmentRef", AttributeValue.fromS(shipmentRef))).build()).item();;
        return (itemMap == null || itemMap.isEmpty()) ? Optional.empty() : Optional.of(fromItemMap(itemMap));
    }

    private ShipmentItem fromItemMap (Map<String, AttributeValue> item){
        return new ShipmentItem(
            item.get("shipmentRef").s(), item.get("manifestNo").s(), item.get("carrierId").s(),
            LocalDate.parse(item.get("dispatchDate").s()), Instant.parse(item.get("registeredAt").s()),
            ShipmentState.valueOf(item.get("state").s()), Integer.parseInt(item.get("parcelCount").n()),
            new BigDecimal(item.get("totalCharge").n()), item.get("manifestKey").s()
        );
    }

    @Override
    public boolean manifestExists(String manifestNo) {
        return dynamo.query(QueryRequest.builder().tableName(table).indexName(MANIFEST_INDEX).keyConditionExpression("manifestNo = :m")
                .expressionAttributeValues(Map.of(":m", AttributeValue.fromS(manifestNo))).limit(1).build()).count() > 0;
    }

    @Override
    public List<ShipmentItem> listByCarrier(String carrierId) {
        QueryRequest request = QueryRequest.builder().tableName(table).indexName(CARRIER_DISPATCH_INDEX).keyConditionExpression("carrierId = :c")
                .expressionAttributeValues(Map.of(":c", AttributeValue.fromS(carrierId))).scanIndexForward(true).build();   //no scan
        return dynamo.queryPaginator(request).items().stream().map(this::fromItemMap).toList();
    }

    @Override
    public void remove(String shipmentRef) {
        dynamo.deleteItem(DeleteItemRequest.builder().tableName(table).key(Map.of("shipmentRef", AttributeValue.fromS(shipmentRef)))
                .returnValues(ReturnValue.ALL_OLD).build());
    }
}

