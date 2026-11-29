package com.chatflow.service;

import com.chatflow.config.ChatFlowProperties;
import com.chatflow.exception.ApiException;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Stores uploads on the local filesystem under random UUID names. User-supplied names never reach the
 * filesystem, and every resolved path is checked to stay inside the storage root (no traversal).
 */
@Service
public class LocalFileStorageService implements StorageService {

    private static final Pattern STORED_NAME = Pattern.compile("^[0-9a-f-]{36}\\.[a-z0-9]{1,5}$");

    private final Path root;

    public LocalFileStorageService(ChatFlowProperties props) throws IOException {
        this.root = Path.of(props.storage().location()).toAbsolutePath().normalize();
        Files.createDirectories(root);
    }

    @Override
    public StoredFile store(InputStream in, String extension, long maxBytes) throws IOException {
        String name = UUID.randomUUID() + "." + extension;
        Path target = resolve(name);
        Path temp = Files.createTempFile(root, "upload-", ".part");
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        long total = 0;
        try (InputStream src = in; OutputStream out = Files.newOutputStream(temp)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = src.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "File exceeds the size limit");
                }
                sha.update(buf, 0, n);
                out.write(buf, 0, n);
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(temp);
            throw e;
        }
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        return new StoredFile(name, total, HexFormat.of().formatHex(sha.digest()));
    }

    @Override
    public Resource load(String storedName) {
        Path p = resolve(storedName);
        if (!Files.isRegularFile(p)) throw ApiException.notFound("File");
        return new FileSystemResource(p);
    }

    @Override
    public void delete(String storedName) {
        try {
            Files.deleteIfExists(resolve(storedName));
        } catch (IOException ignored) {
            // best effort
        }
    }

    private Path resolve(String storedName) {
        if (!STORED_NAME.matcher(storedName).matches()) throw ApiException.badRequest("Invalid file reference");
        Path p = root.resolve(storedName).normalize();
        if (!p.startsWith(root)) throw ApiException.badRequest("Invalid file reference");
        return p;
    }
}
