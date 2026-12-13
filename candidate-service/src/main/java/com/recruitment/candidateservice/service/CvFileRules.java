package com.recruitment.candidateservice.service;

import com.recruitment.candidateservice.exception.InvalidFileException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class CvFileRules {

    static final int MAX_BYTES = 5 * 1024 * 1024;
    public static final String REJECTED = "CV must be a PDF or DOCX of at most 5 MB";

    private CvFileRules() {
    }

    static String requirePdfOrDocx(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new InvalidFileException("A CV file is required");
        }
        if (bytes.length > MAX_BYTES) {
            throw new InvalidFileException(REJECTED);
        }
        if (isPdf(bytes)) {
            return "pdf";
        }
        if (isDocx(bytes)) {
            return "docx";
        }
        throw new InvalidFileException(REJECTED);
    }

    private static boolean isPdf(byte[] bytes) {
        return bytes.length >= 5
                && bytes[0] == '%'
                && bytes[1] == 'P'
                && bytes[2] == 'D'
                && bytes[3] == 'F'
                && bytes[4] == '-';
    }

    private static boolean isDocx(byte[] bytes) {
        if (bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K') {
            return false;
        }
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if ("word/document.xml".equals(entry.getName())) {
                    return true;
                }
            }
            return false;
        } catch (IOException ex) {
            return false;
        }
    }
}
