package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Integration tests for {@link S3ManifestArchive} against a real S3 API served by LocalStack (the
 * app's default {@code AWS_ENDPOINT}, http://localhost:4566).
 *
 * The class creates its own throw-away bucket and deletes it (and its objects) afterwards, so it
 * never touches the bucket the app uses. If LocalStack is not reachable the whole class is skipped
 * (not failed), with a message on the console.
 *
 * Every test uses its own random keys, so tests do not see each other's objects.
 */
class S3ManifestArchiveTest {

    private static S3Client s3;
    private static String bucket;
    private static S3ManifestArchive archive;

    @BeforeAll
    static void createBucket() {
        String endpoint = System.getenv().getOrDefault("AWS_ENDPOINT", "http://localhost:4566");
        s3 = S3Client.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.of(System.getenv().getOrDefault("AWS_REGION", "eu-central-1")))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                .forcePathStyle(true) // LocalStack serves buckets by path, not by sub-domain
                .build();

        boolean reachable;
        try {
            s3.listBuckets();
            reachable = true;
        } catch (RuntimeException e) {
            reachable = false;
        }
        System.out.println(reachable ? "LocalStack S3 reachable at " + endpoint : "LocalStack S3 NOT reachable at " + endpoint + " - skipping S3ManifestArchiveTest");
        assumeTrue(reachable, "LocalStack not reachable at " + endpoint);
        String bucketName = "test-manifests-" + UUID.randomUUID();
        s3.createBucket(b -> b.bucket(bucketName));
        bucket = bucketName;
        archive = new S3ManifestArchive(s3, new DispatchProperties(new DispatchProperties.Archive(bucket), null, null));
        System.out.println("Created test bucket " + bucket);
    }

    @AfterAll
    static void deleteBucket() {
        if (bucket != null) {
            for (S3Object object : s3.listObjectsV2(b -> b.bucket(bucket)).contents()) {
                s3.deleteObject(b -> b.bucket(bucket).key(object.key()));
            }
            s3.deleteBucket(b -> b.bucket(bucket));
            System.out.println("Deleted test bucket " + bucket);
        }
        if (s3 != null) {
            s3.close();
        }
    }

    @Test
    void archiveThenFetchReturnsTheExactBytes() {
        String key = ManifestKeys.keyFor("C-" + UUID.randomUUID(), "S-" + UUID.randomUUID());
        // odd spacing, CRLF, a trailing newline and a non-ASCII character: nothing may be normalised
        byte[] raw = "{\n  \"manifestNo\" :  \"M-\u00fc\",\r\n \"notes\": \"keep   my   spacing\"\n}\n".getBytes(StandardCharsets.UTF_8);
        archive.archive(key, raw);
        Optional<byte[]> fetched = archive.fetch(key);
        assertThat(fetched).isPresent();
        assertThat(fetched.get()).isEqualTo(raw);
        System.out.println("Archived and fetched " + key + " (" + raw.length + " bytes, identical)");
    }

    @Test
    void archivedObjectHasContentTypeApplicationJson() {
        String key = ManifestKeys.keyFor("C-" + UUID.randomUUID(), "S-" + UUID.randomUUID());
        archive.archive(key, "{}".getBytes(StandardCharsets.UTF_8));
        String contentType = s3.headObject(b -> b.bucket(bucket).key(key)).contentType();
        assertThat(contentType).isEqualTo("application/json");
        System.out.println("Object " + key + " is stored with content type " + contentType);
    }

    @Test
    void archivingTheSameKeyTwiceOverwrites() {
        String key = ManifestKeys.keyFor("C-" + UUID.randomUUID(), "S-" + UUID.randomUUID());
        archive.archive(key, "{\"version\":1}".getBytes(StandardCharsets.UTF_8));
        archive.archive(key, "{\"version\":2}".getBytes(StandardCharsets.UTF_8));
        assertThat(archive.fetch(key).orElseThrow()).isEqualTo("{\"version\":2}".getBytes(StandardCharsets.UTF_8));
        System.out.println("Second archive of " + key + " replaced the first");
    }

    @Test
    void fetchOfAMissingKeyIsEmpty() {
        String key = ManifestKeys.keyFor("C-" + UUID.randomUUID(), "S-" + UUID.randomUUID());
        assertThat(archive.fetch(key)).isEmpty();
        System.out.println("fetch of missing key " + key + " -> Optional.empty");
    }

    @Test
    void removeThenFetchIsEmpty() {
        String key = ManifestKeys.keyFor("C-" + UUID.randomUUID(), "S-" + UUID.randomUUID());
        archive.archive(key, "{}".getBytes(StandardCharsets.UTF_8));
        assertThat(archive.fetch(key)).isPresent();
        archive.remove(key);
        assertThat(archive.fetch(key)).isEmpty();
        System.out.println("Removed " + key + ": fetch now returns Optional.empty");
    }

    @Test
    void removeOnlyAffectsThatKey() {
        String carrierId = "C-" + UUID.randomUUID();
        String removedKey = ManifestKeys.keyFor(carrierId, "S-" + UUID.randomUUID());
        String keptKey = ManifestKeys.keyFor(carrierId, "S-" + UUID.randomUUID());
        archive.archive(removedKey, "{\"n\":1}".getBytes(StandardCharsets.UTF_8));
        archive.archive(keptKey, "{\"n\":2}".getBytes(StandardCharsets.UTF_8));
        archive.remove(removedKey);
        assertThat(archive.fetch(removedKey)).isEmpty();
        assertThat(archive.fetch(keptKey).orElseThrow()).isEqualTo("{\"n\":2}".getBytes(StandardCharsets.UTF_8));
        System.out.println("Removed " + removedKey + ", sibling " + keptKey + " untouched");
    }

    @Test
    void removeOfAMissingKeyDoesNotFail() {
        String key = ManifestKeys.keyFor("C-" + UUID.randomUUID(), "S-" + UUID.randomUUID());
        assertThatCode(() -> archive.remove(key)).doesNotThrowAnyException();
        System.out.println("remove of missing key " + key + " is not an error");
    }

    @Test
    void fetchFromAMissingBucketIsNotSwallowed() {
        S3ManifestArchive wrongBucket = new S3ManifestArchive(s3, new DispatchProperties(new DispatchProperties.Archive("no-such-bucket-" + UUID.randomUUID()), null, null));
        // only a missing KEY means "empty"; a missing bucket is a real failure and must surface
        assertThatThrownBy(() -> wrongBucket.fetch("manifests/C-1/S-1.json")).isInstanceOf(NoSuchBucketException.class);
        System.out.println("fetch from a missing bucket throws NoSuchBucketException (not Optional.empty)");
    }
}