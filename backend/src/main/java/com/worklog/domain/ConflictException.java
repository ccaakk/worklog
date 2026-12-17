package com.worklog.domain;

public class ConflictException extends DomainException {
    public ConflictException(String message) {
        super(message);
    }
}
