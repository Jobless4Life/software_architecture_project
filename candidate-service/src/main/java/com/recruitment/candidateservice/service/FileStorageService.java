package com.recruitment.candidateservice.service;

import com.recruitment.candidateservice.config.FileUploadProperties;
import com.recruitment.candidateservice.exception.InvalidFileException;
import com.recruitment.candidateservice.exception.StorageException;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

@Service
public class FileStorageService {

    private final Path uploadRoot;

    public FileStorageService(FileUploadProperties properties) {
        this.uploadRoot = Path.of(properties.getUploadDir()).toAbsolutePath().normalize();
    }

    public StoredFile storeCv(UUID candidateId, MultipartFile file) {
        if (file == null) {
            throw new InvalidFileException("A CV file is required");
        }
        String original = file.getOriginalFilename() == null ? "cv" : file.getOriginalFilename();
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new InvalidFileException("Could not read CV file");
        }
        if (bytes.length == 0) {
            throw new InvalidFileException(
                    "CV file is empty (0 bytes): " + original
                            + ". In Postman use Body → form-data → key 'files' with type File (not Text), then Select Files."
            );
        }
        return storeCv(candidateId, original, bytes, file.getContentType());
    }

    public StoredFile storeCv(UUID candidateId, String originalFilename, byte[] bytes, String contentType) {
        if (bytes == null || bytes.length == 0) {
            throw new InvalidFileException("A CV file is required");
        }
        String original = originalFilename == null || originalFilename.isBlank() ? "cv" : originalFilename;
        if (bytes.length > CvFileRules.MAX_BYTES) {
            throw new InvalidFileException(CvFileRules.REJECTED);
        }
        String kind = CvFileRules.requirePdfOrDocx(bytes);
        Path directory = uploadRoot.resolve(candidateId.toString());
        try {
            Files.createDirectories(directory);
            String storedName = UUID.randomUUID() + "." + kind;
            Path destination = directory.resolve(storedName);
            Files.write(destination, bytes);
            return new StoredFile(original, destination.toString(), contentType, bytes.length);
        } catch (IOException ex) {
            throw new StorageException("Could not store CV on server", ex);
        }
    }

    public Resource loadAsResource(String storagePath) {
        Path path = Path.of(storagePath).toAbsolutePath().normalize();
        if (!path.startsWith(uploadRoot)) {
            throw new InvalidFileException("Invalid document storage path");
        }
        if (!Files.isRegularFile(path)) {
            throw new InvalidFileException("Document file is missing on server");
        }
        return new FileSystemResource(path);
    }

    public byte[] readBytes(String storagePath) {
        try {
            return Files.readAllBytes(loadAsResource(storagePath).getFile().toPath());
        } catch (IOException ex) {
            throw new StorageException("Could not read CV file on server", ex);
        }
    }

    public void deleteStoredFile(String storagePath) {
        if (storagePath == null || storagePath.isBlank()) {
            return;
        }
        Path path = Path.of(storagePath).toAbsolutePath().normalize();
        if (!path.startsWith(uploadRoot)) {
            throw new InvalidFileException("Invalid document storage path");
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            throw new StorageException("Could not delete CV file on server", ex);
        }
    }

    public record StoredFile(String originalFilename, String storagePath, String contentType, long sizeBytes) {
    }
}
