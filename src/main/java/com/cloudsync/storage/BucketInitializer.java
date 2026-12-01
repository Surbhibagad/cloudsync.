package com.cloudsync.storage;

import com.cloudsync.config.StorageProperties;
import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Makes sure the storage bucket exists when the application starts.
 *
 * <p>A new bucket is private by default: no anonymous access policy is attached, so every
 * request needs credentials. If storage is unreachable the application stops with a clear
 * message instead of failing later during the first upload.
 */
@Component
public class BucketInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BucketInitializer.class);

    private final MinioClient minioClient;
    private final StorageProperties properties;

    public BucketInitializer(MinioClient minioClient, StorageProperties properties) {
        this.minioClient = minioClient;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        String bucket = properties.bucket();
        try {
            boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (exists) {
                log.info("Storage bucket '{}' already exists", bucket);
                return;
            }
            minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            log.info("Created private storage bucket '{}'", bucket);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot reach or initialize object storage bucket '" + bucket
                    + "' at " + properties.endpoint()
                    + ". Is the storage container running and are the credentials in .env correct?", e);
        }
    }
}
