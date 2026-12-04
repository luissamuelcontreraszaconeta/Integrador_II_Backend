package com.exportrace.exception;

import java.time.LocalDateTime;
import java.util.Map;

public class ErrorResponse {
    private String timestamp;
    private int status;
    private String errorCode;
    private String correlationId;
    private String message;
    private String path;
    private Map<String, String> errors;

    public ErrorResponse() {
        this.timestamp = LocalDateTime.now().toString();
    }

    public ErrorResponse(int status, String message, String path) {
        this.timestamp = LocalDateTime.now().toString();
        this.status = status;
        this.errorCode = "HTTP_" + status;
        this.message = message;
        this.path = path;
    }

    public ErrorResponse(int status, String message, String path, Map<String, String> errors) {
        this.timestamp = LocalDateTime.now().toString();
        this.status = status;
        this.errorCode = "HTTP_" + status;
        this.message = message;
        this.path = path;
        this.errors = errors;
    }

    public ErrorResponse(int status, String errorCode, String correlationId, String message, String path) {
        this.timestamp = LocalDateTime.now().toString();
        this.status = status;
        this.errorCode = errorCode;
        this.correlationId = correlationId;
        this.message = message;
        this.path = path;
    }

    public ErrorResponse(int status, String errorCode, String correlationId, String message, String path, Map<String, String> errors) {
        this.timestamp = LocalDateTime.now().toString();
        this.status = status;
        this.errorCode = errorCode;
        this.correlationId = correlationId;
        this.message = message;
        this.path = path;
        this.errors = errors;
    }

    public String getTimestamp() { return timestamp; }
    public void setTimestamp(String timestamp) { this.timestamp = timestamp; }

    public int getStatus() { return status; }
    public void setStatus(int status) { this.status = status; }

    public String getErrorCode() { return errorCode; }
    public void setErrorCode(String errorCode) { this.errorCode = errorCode; }

    public String getCorrelationId() { return correlationId; }
    public void setCorrelationId(String correlationId) { this.correlationId = correlationId; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public String getPath() { return path; }
    public void setPath(String path) { this.path = path; }

    public Map<String, String> getErrors() { return errors; }
    public void setErrors(Map<String, String> errors) { this.errors = errors; }
}
