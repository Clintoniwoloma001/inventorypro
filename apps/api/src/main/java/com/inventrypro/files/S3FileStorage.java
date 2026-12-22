package com.inventrypro.files;

import com.inventrypro.common.AppProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.net.URI;

/** Files in an S3-compatible bucket (AWS S3, Cloudflare R2, MinIO, Backblaze B2…). The bucket must not be public. */
@Component
@ConditionalOnProperty(name = "app.storage.provider", havingValue = "s3")
public class S3FileStorage implements FileStorage {
    private final S3Client s3;
    private final String bucket;
    private final DatabaseFileStorage before;

    public S3FileStorage(AppProperties props, NamedParameterJdbcTemplate jdbc) {
        this.before = new DatabaseFileStorage(jdbc);
        AppProperties.Storage.S3 c = props.storage().s3();
        if (c == null || c.bucket() == null || c.bucket().isBlank()) throw new IllegalStateException("S3_BUCKET must be set when STORAGE_PROVIDER=s3");
        // Plain bodies: no signed chunks, and checksums only where needed. Not every S3-compatible store unwraps them.
        var b = S3Client.builder().requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED).responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .httpClient(UrlConnectionHttpClient.create()).region(Region.of(c.region()))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(c.accessKey(), c.secretKey())))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(c.pathStyle()).chunkedEncodingEnabled(false).build());
        if (c.endpoint() != null && !c.endpoint().isBlank()) b.endpointOverride(URI.create(c.endpoint()));
        this.s3 = b.build();
        this.bucket = c.bucket();
        LoggerFactory.getLogger(S3FileStorage.class).info("Uploaded files are kept in the bucket {}", bucket);
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(), RequestBody.fromBytes(bytes));
    }

    @Override
    public byte[] get(String key) {
        try {
            return s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build()).asByteArray();
        } catch (NoSuchKeyException e) {
            return before.get(key);   // saved while files were still kept in the database
        }
    }

    @Override
    public void delete(String key) {
        before.delete(key);
        s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    }
}
