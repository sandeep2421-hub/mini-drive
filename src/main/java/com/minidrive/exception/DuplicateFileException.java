package com.minidrive.exception;

import lombok.Getter;

@Getter
public class DuplicateFileException extends RuntimeException {

    private final String sha256Hash;

    public DuplicateFileException(String message, String sha256Hash) {
        super(message);
        this.sha256Hash = sha256Hash;
    }
}
