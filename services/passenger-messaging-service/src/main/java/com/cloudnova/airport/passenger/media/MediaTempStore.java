package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.config.AppProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;

@Component
public class MediaTempStore {

    private static final String PREFIX = "cloudnova-media-";

    private final Path directory;

    public MediaTempStore(AppProperties properties) {
        String configured = properties.getMedia().getTempDir();
        this.directory = configured == null || configured.isBlank()
                ? Paths.get(System.getProperty("java.io.tmpdir"), "cloudnova-media")
                : Paths.get(configured);
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create media temporary directory", e);
        }
    }

    public Path create() {
        try {
            try {
                return Files.createTempFile(directory, PREFIX, ".bin",
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
            } catch (UnsupportedOperationException e) {
                return Files.createTempFile(directory, PREFIX, ".bin");
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create private media temporary file", e);
        }
    }

    public void delete(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
        }
    }

    public int cleanupOlderThan(Duration age) {
        Instant cutoff = Instant.now().minus(age);
        try (Stream<Path> files = Files.list(directory)) {
            int deleted = 0;
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                try {
                    if (!file.getFileName().toString().startsWith(PREFIX)) {
                        continue;
                    }
                    if (Files.getLastModifiedTime(file).toInstant().isBefore(cutoff)) {
                        Files.deleteIfExists(file);
                        deleted++;
                    }
                } catch (IOException ignored) {
                }
            }
            return deleted;
        } catch (IOException e) {
            return 0;
        }
    }

    public Path directory() {
        return directory;
    }
}
