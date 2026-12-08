package com.exportrace.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private String resolveCorrelationId(HttpServletRequest request) {
        if (request != null) {
            String header = request.getHeader("X-Correlation-Id");
            if (header != null && header.matches("[a-zA-Z0-9._-]{4,64}")) {
                return header;
            }
        }
        return "err-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private ResponseEntity<ErrorResponse> buildResponse(HttpStatus status, String errorCode, String message, HttpServletRequest request, Map<String, String> fieldErrors) {
        String correlationId = resolveCorrelationId(request);
        String path = request != null ? request.getRequestURI() : "";
        ErrorResponse body = new ErrorResponse(status.value(), errorCode, correlationId, message, path, fieldErrors);
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Correlation-Id", correlationId);
        return new ResponseEntity<>(body, headers, status);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorResponse> handleResponseStatusException(ResponseStatusException ex, HttpServletRequest request) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        if (status == null) status = HttpStatus.BAD_REQUEST;
        String safeMessage = ex.getReason() != null && !ex.getReason().isBlank()
                ? ex.getReason()
                : "No se pudo completar la solicitud.";
        return buildResponse(status, "HTTP_" + status.value(), safeMessage, request, null);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidationExceptions(MethodArgumentNotValidException ex, HttpServletRequest request) {
        Map<String, String> errors = new HashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            errors.put(error.getField(), error.getDefaultMessage());
        }
        String primaryMessage = errors.values().stream().findFirst().orElse("Error de validación en campos del formulario");
        return buildResponse(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", primaryMessage, request, errors);
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ErrorResponse> handleOptimisticLockException(ObjectOptimisticLockingFailureException ex, HttpServletRequest request) {
        return buildResponse(
                HttpStatus.CONFLICT,
                "OPTIMISTIC_LOCK_CONFLICT",
                "El lote fue modificado por otro usuario. Actualice la información antes de volver a guardar.",
                request,
                null
        );
    }

    @ExceptionHandler(jakarta.persistence.OptimisticLockException.class)
    public ResponseEntity<ErrorResponse> handleJpaOptimisticLockException(jakarta.persistence.OptimisticLockException ex, HttpServletRequest request) {
        return buildResponse(
                HttpStatus.CONFLICT,
                "OPTIMISTIC_LOCK_CONFLICT",
                "El lote fue modificado por otro usuario. Actualice la información antes de volver a guardar.",
                request,
                null
        );
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorResponse> handleDataIntegrityViolation(DataIntegrityViolationException ex, HttpServletRequest request) {
        String msg = ex.getMessage() != null && ex.getMessage().toLowerCase().contains("unique")
                ? "Conflicto de unicidad: Ya existe un registro con el mismo código o identificador único."
                : "Error de integridad de datos en base de datos.";
        return buildResponse(HttpStatus.CONFLICT, "DATA_INTEGRITY_VIOLATION", msg, request, null);
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ErrorResponse> handleDataAccessException(DataAccessException ex, HttpServletRequest request) {
        String correlationId = resolveCorrelationId(request);
        log.error("[GlobalExceptionHandler] [{}] Error de acceso a base de datos en {}: {}",
                correlationId, request != null ? request.getRequestURI() : "N/A", ex.getMessage(), ex);
        ErrorResponse body = new ErrorResponse(
                HttpStatus.SERVICE_UNAVAILABLE.value(),
                "DB_UNAVAILABLE",
                correlationId,
                "El servicio de base de datos no está disponible temporalmente. Intente nuevamente en unos momentos.",
                request != null ? request.getRequestURI() : ""
        );
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Correlation-Id", correlationId);
        return new ResponseEntity<>(body, headers, HttpStatus.SERVICE_UNAVAILABLE);
    }

    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDeniedException(org.springframework.security.access.AccessDeniedException ex, HttpServletRequest request) {
        return buildResponse(
                HttpStatus.FORBIDDEN,
                "ACCESS_DENIED",
                "Acceso denegado: No posee los permisos requeridos para ejecutar esta acción.",
                request,
                null
        );
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleMaxUploadSizeExceeded(MaxUploadSizeExceededException ex, HttpServletRequest request) {
        return buildResponse(
                HttpStatus.PAYLOAD_TOO_LARGE,
                "FILE_TOO_LARGE",
                "El archivo o conjunto de evidencias excede el tamaño máximo permitido (imágenes hasta 5 MB, PDF hasta 15 MB, total 25 MB).",
                request,
                null
        );
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleIllegalArgumentException(IllegalArgumentException ex, HttpServletRequest request) {
        String msg = ex.getMessage() != null && !ex.getMessage().isBlank()
                ? ex.getMessage()
                : "Parámetro inválido en la solicitud.";
        return buildResponse(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", msg, request, null);
    }

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ErrorResponse> handleRuntimeException(RuntimeException ex, HttpServletRequest request) {
        // Preserve intentional domain RuntimeExceptions without underlying technical cause (AuthService/UserService/RoleService)
        if (ex.getClass().equals(RuntimeException.class) && ex.getCause() == null && ex.getMessage() != null && !ex.getMessage().isBlank()) {
            return buildResponse(HttpStatus.BAD_REQUEST, "BUSINESS_ERROR", ex.getMessage(), request, null);
        }

        String correlationId = resolveCorrelationId(request);
        log.error("[GlobalExceptionHandler] [{}] Error interno no controlado ({}) en {}: {}",
                correlationId, ex.getClass().getSimpleName(), request != null ? request.getRequestURI() : "N/A", ex.getMessage(), ex);
        ErrorResponse body = new ErrorResponse(
                HttpStatus.INTERNAL_SERVER_ERROR.value(),
                "INTERNAL_SERVER_ERROR",
                correlationId,
                "Ocurrió un error interno inesperado al procesar la solicitud. Si el problema persiste, repórtalo indicando el código de referencia.",
                request != null ? request.getRequestURI() : ""
        );
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Correlation-Id", correlationId);
        return new ResponseEntity<>(body, headers, HttpStatus.INTERNAL_SERVER_ERROR);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGenericException(Exception ex, HttpServletRequest request) {
        String correlationId = resolveCorrelationId(request);
        log.error("[GlobalExceptionHandler] [{}] Error general ({}) en {}: {}",
                correlationId, ex.getClass().getSimpleName(), request != null ? request.getRequestURI() : "N/A", ex.getMessage(), ex);
        ErrorResponse body = new ErrorResponse(
                HttpStatus.INTERNAL_SERVER_ERROR.value(),
                "INTERNAL_SERVER_ERROR",
                correlationId,
                "Ocurrió un error interno inesperado al procesar la solicitud. Si el problema persiste, repórtalo indicando el código de referencia.",
                request != null ? request.getRequestURI() : ""
        );
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Correlation-Id", correlationId);
        return new ResponseEntity<>(body, headers, HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
