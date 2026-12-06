package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Integration tests for {@link DynamoShipmentRepository} against a real DynamoDB API served by
 * LocalStack (the app's default {@code AWS_ENDPOINT}, http://localhost:4566).
 *
 * The class creates its own throw-away table with the same key schema and both GSIs, and deletes it
 * afterwards, so it never touches the table the app uses. If LocalStack is not reachable the whole
 * class is skipped (not failed), with a message on the console.
 *
 * Every test uses its own random ids, so tests do not see each other's items.
 */
class DynamoShipmentRepositoryTest {

    private static DynamoDbClient dynamo;
    private static String table;
    private static DynamoShipmentRepository repository;

    @BeforeAll
    static void createTable() {
        String endpoint = System.getenv().getOrDefault("AWS_ENDPOINT", "http://localhost:4566");
        dynamo = DynamoDbClient.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.of(System.getenv().getOrDefault("AWS_REGION", "eu-central-1")))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                .build();

        boolean reachable;
        try {
            dynamo.listTables();
            reachable = true;
        } catch (RuntimeException e) {
            reachable = false;
        }
        System.out.println(reachable ? "LocalStack DynamoDB reachable at " + endpoint
                : "LocalStack DynamoDB NOT reachable at " + endpoint + " - skipping DynamoShipmentRepositoryTest");
        assumeTrue(reachable, "LocalStack not reachable at " + endpoint);

        String tableName = "test-shipments-" + UUID.randomUUID();
        dynamo.createTable(CreateTableRequest.builder()
                .tableName(tableName)
                .billingMode(BillingMode.PAY_PER_REQUEST)
                .attributeDefinitions(
                        AttributeDefinition.builder().attributeName("shipmentRef").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("manifestNo").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("carrierId").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("dispatchDate").attributeType(ScalarAttributeType.S).build())
                .keySchema(KeySchemaElement.builder().attributeName("shipmentRef").keyType(KeyType.HASH).build())
                .globalSecondaryIndexes(
                        GlobalSecondaryIndex.builder().indexName(DynamoShipmentRepository.MANIFEST_INDEX)
                                .keySchema(KeySchemaElement.builder().attributeName("manifestNo").keyType(KeyType.HASH).build()).projection(Projection.builder().projectionType(ProjectionType.ALL).build()).build(),
                        GlobalSecondaryIndex.builder().indexName(DynamoShipmentRepository.CARRIER_DISPATCH_INDEX)
                                .keySchema(KeySchemaElement.builder().attributeName("carrierId").keyType(KeyType.HASH).build(), KeySchemaElement.builder().attributeName("dispatchDate").keyType(KeyType.RANGE).build()).projection(Projection.builder().projectionType(ProjectionType.ALL).build()).build())
                .build());
        dynamo.waiter().waitUntilTableExists(b -> b.tableName(tableName));

        table = tableName;
        repository = new DynamoShipmentRepository(dynamo, new DispatchProperties(null, new DispatchProperties.Shipments(table), null));
        System.out.println("Created test table " + table);
    }

    @AfterAll
    static void deleteTable() {
        if (table != null) {
            dynamo.deleteTable(b -> b.tableName(table));
            System.out.println("Deleted test table " + table);
        }
        if (dynamo != null) {
            dynamo.close();
        }
    }

    @Test
    void putGetSameItem() {
        String ref = "S-" + UUID.randomUUID();
        ShipmentItem item = new ShipmentItem(ref, "M-" + UUID.randomUUID(), "C-" + UUID.randomUUID(), LocalDate.of(2026, 12, 10), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 2, new BigDecimal("8.50"), "manifests/C-1/" + ref + ".json");

        repository.put(item);
        Optional<ShipmentItem> read = repository.get(ref);

        assertThat(read).isPresent();
        // DynamoDB normalises numbers (8.50 may come back as 8.5), so BigDecimals are compared by value
        assertThat(read.get()).usingRecursiveComparison().withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(item);
        System.out.println("Put and got " + ref + ": stored totalCharge 8.50, read back " + read.get().totalCharge());
    }

    @Test
    void putRefOverwrites() {
        String ref = "S-" + UUID.randomUUID();
        String manifestNo = "M-" + UUID.randomUUID();
        String carrierId = "C-" + UUID.randomUUID();
        repository.put(new ShipmentItem(ref, manifestNo, carrierId, LocalDate.of(2026, 12, 10), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 1, new BigDecimal("8.25"), "manifests/x/" + ref + ".json"));
        repository.put(new ShipmentItem(ref, manifestNo, carrierId, LocalDate.of(2026, 12, 10), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 3, new BigDecimal("30.00"), "manifests/x/" + ref + ".json"));
        assertThat(repository.get(ref).orElseThrow().parcelCount()).isEqualTo(3);
        assertThat(repository.listByCarrier(carrierId)).hasSize(1);
        System.out.println("Second put of " + ref + " replaced the first (parcelCount 1 -> 3, still one item)");
    }

    @Test
    void getUnknownShipment() {
        assertThat(repository.get("S-" + UUID.randomUUID())).isEmpty();
        System.out.println("get of an unknown shipmentRef -> Optional.empty");
    }

    @Test
    void manifestExistsTrueRegisteredManifestNo() {
        String ref = "S-" + UUID.randomUUID();
        String manifestNo = "M-" + UUID.randomUUID();
        repository.put(new ShipmentItem(ref, manifestNo, "C-" + UUID.randomUUID(), LocalDate.of(2026, 12, 10), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 1, new BigDecimal("8.25"), "manifests/x/" + ref + ".json"));
        assertThat(repository.manifestExists(manifestNo)).isTrue();
        assertThat(repository.manifestExists("M-" + UUID.randomUUID())).isFalse();
        System.out.println("manifestExists: true for " + manifestNo + ", false for an unregistered number");
    }

    @Test
    void listByCarrierReturnsOldest() {
        String carrierId = "C-" + UUID.randomUUID();
        String otherCarrierId = "C-" + UUID.randomUUID();
        // inserted out of order on purpose: Dec 3, Dec 1, Dec 2
        repository.put(new ShipmentItem("S-" + UUID.randomUUID(), "M-" + UUID.randomUUID(), carrierId, LocalDate.of(2026, 12, 3), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 1, new BigDecimal("8.25"), "manifests/x/a.json"));
        repository.put(new ShipmentItem("S-" + UUID.randomUUID(), "M-" + UUID.randomUUID(), carrierId, LocalDate.of(2026, 12, 1), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 1, new BigDecimal("8.25"), "manifests/x/b.json"));
        repository.put(new ShipmentItem("S-" + UUID.randomUUID(), "M-" + UUID.randomUUID(), carrierId, LocalDate.of(2026, 12, 2), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 1, new BigDecimal("8.25"), "manifests/x/c.json"));
        repository.put(new ShipmentItem("S-" + UUID.randomUUID(), "M-" + UUID.randomUUID(), otherCarrierId, LocalDate.of(2026, 12, 2), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 1, new BigDecimal("8.25"), "manifests/x/d.json"));

        List<ShipmentItem> result = repository.listByCarrier(carrierId);
        assertThat(result).extracting(ShipmentItem::dispatchDate).containsExactly(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 3));
        assertThat(result).extracting(ShipmentItem::carrierId).containsOnly(carrierId);
        System.out.println("listByCarrier returned 3 shipments oldest first (Dec 1, Dec 2, Dec 3), other carrier excluded");
    }

    @Test
    void listByCarrierReturnsShipmentOnDate() {
        String carrierId = "C-" + UUID.randomUUID();
        String refOne = "S-" + UUID.randomUUID();
        String refTwo = "S-" + UUID.randomUUID();
        repository.put(new ShipmentItem(refOne, "M-" + UUID.randomUUID(), carrierId, LocalDate.of(2026, 12, 5), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 1, new BigDecimal("8.25"), "manifests/x/one.json"));
        repository.put(new ShipmentItem(refTwo, "M-" + UUID.randomUUID(), carrierId, LocalDate.of(2026, 12, 5), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 1, new BigDecimal("8.25"), "manifests/x/two.json"));
        List<ShipmentItem> result = repository.listByCarrier(carrierId);
        assertThat(result).extracting(ShipmentItem::shipmentRef).containsExactlyInAnyOrder(refOne, refTwo);
        System.out.println("Two shipments with the same carrier and dispatchDate are both listed");
    }

    @Test
    void listByCarrierShipmentEmpty() {
        assertThat(repository.listByCarrier("C-" + UUID.randomUUID())).isEmpty();
        System.out.println("listByCarrier for an unknown carrier -> empty list");
    }

    @Test
    void removeDeletesShipment() {
        String carrierId = "C-" + UUID.randomUUID();
        String removedRef = "S-" + UUID.randomUUID();
        String removedManifestNo = "M-" + UUID.randomUUID();
        String keptRef = "S-" + UUID.randomUUID();
        repository.put(new ShipmentItem(removedRef, removedManifestNo, carrierId, LocalDate.of(2026, 12, 1), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 1, new BigDecimal("8.25"), "manifests/x/removed.json"));
        repository.put(new ShipmentItem(keptRef, "M-" + UUID.randomUUID(), carrierId, LocalDate.of(2026, 12, 2), Instant.parse("2026-12-01T10:00:00Z"), ShipmentState.REGISTERED, 1, new BigDecimal("8.25"), "manifests/x/kept.json"));

        repository.remove(removedRef);

        assertThat(repository.get(removedRef)).isEmpty();
        assertThat(repository.get(keptRef)).isPresent();
        // the indexes follow the table (LocalStack applies them immediately; real AWS is eventually consistent)
        assertThat(repository.manifestExists(removedManifestNo)).isFalse();
        assertThat(repository.listByCarrier(carrierId)).extracting(ShipmentItem::shipmentRef).containsExactly(keptRef);
        System.out.println("Removed " + removedRef + ": gone from the table and both indexes, " + keptRef + " untouched");
    }

    @Test
    void removeOfAnUnknownShipmentDoesNotFail() {
        assertThatCode(() -> repository.remove("S-" + UUID.randomUUID())).doesNotThrowAnyException();
        System.out.println("remove of an unknown shipmentRef is not an error");
    }
}