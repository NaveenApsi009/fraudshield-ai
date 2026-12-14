package edu.classroom.fraud;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice(basePackageClasses = FraudApplication.class)
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);
    public record ErrorBody(int status, String message, String requestId, List<String> errors) {}

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorBody> invalid(MethodArgumentNotValidException error, HttpServletRequest request) {
        var fields = error.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage()).distinct().sorted().toList();
        return response(HttpStatus.BAD_REQUEST, "Check the input fields.", fields, request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorBody> malformed(HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "Supply valid JSON with the documented fields and values.", List.of(), request);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorBody> invalidFilter(MethodArgumentTypeMismatchException error, HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "Invalid value for " + error.getName() + ".", List.of(), request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorBody> invalidType(HttpServletRequest request) {
        return response(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Use Content-Type: application/json.", List.of(), request);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ErrorBody> rejected(ResponseStatusException error, HttpServletRequest request) {
        return response(error.getStatusCode(), error.getReason(), List.of(), request);
    }

    @ExceptionHandler(JsonWorkspace.StorageException.class)
    ResponseEntity<ErrorBody> storage(JsonWorkspace.StorageException error, HttpServletRequest request) {
        log.error("requestId={} workspace write failed", RequestBoundary.id(request), error);
        return response(HttpStatus.SERVICE_UNAVAILABLE, "Workspace write failed. No changes were committed.", List.of(), request);
    }

    private ResponseEntity<ErrorBody> response(HttpStatusCode status, String message, List<String> errors,
                                              HttpServletRequest request) {
        return ResponseEntity.status(status).body(new ErrorBody(status.value(), message, RequestBoundary.id(request), errors));
    }
}
