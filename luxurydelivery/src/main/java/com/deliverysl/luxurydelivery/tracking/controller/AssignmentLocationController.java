package com.deliverysl.luxurydelivery.tracking.controller;

import com.deliverysl.luxurydelivery.tracking.dto.AssignmentLocation;
import com.deliverysl.luxurydelivery.tracking.dto.AssignmentLocation.Sample;
import com.deliverysl.luxurydelivery.tracking.service.AssignmentLocationService;
import com.deliverysl.luxurydelivery.tracking.service.AssignmentLocationService.Rejection;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.deliverysl.luxurydelivery.tracking.service.AssignmentLocationService.SEND_INTERVAL_SECONDS;
import static org.springframework.http.HttpHeaders.RETRY_AFTER;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name = "bearerAuth")
@Profile("postgres & dispatch & assignment-tracking")
@RequiredArgsConstructor
@Slf4j
public class AssignmentLocationController {
    private static final String LOCATION = "/assignments/{assignmentId}/location";
    private static final int MAX_BODY_BYTES = 1024;
    private static final long MAX_SEQUENCE = 9_007_199_254_740_991L;
    private static final Pattern SAMPLE_TIME = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?(Z|[+-]\\d{2}:\\d{2})");
    private final AssignmentLocationService locations;
    private final JsonMapper json;

    @GetMapping("/orders/{orderId}/tracking")
    @Operation(operationId = "getOrderTracking", summary = "Consultar la última posición durante la entrega de un pedido propio")
    public ResponseEntity<AssignmentLocation> forOrder(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor, @PathVariable @Positive long orderId,
            HttpServletRequest request) {
        requireNoQuery(request);
        return privateResponse(locations.forOrder(actor.getId(), orderId));
    }

    @GetMapping(LOCATION)
    @Operation(operationId = "getAssignmentLocation", summary = "Consultar la última posición de la asignación vigente")
    public ResponseEntity<AssignmentLocation> forAssignment(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor, @PathVariable UUID assignmentId,
            HttpServletRequest request) {
        requireNoQuery(request);
        return privateResponse(locations.forAssignment(actor.getId(), assignmentId));
    }

    @PutMapping(path = LOCATION, consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "putAssignmentLocation", summary = "Publicar una posición de un encargo propio en reparto",
            requestBody = @RequestBody(required = true, content = @Content(schema = @Schema(implementation = Sample.class))))
    public ResponseEntity<Void> publish(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor, @PathVariable UUID assignmentId,
            HttpServletRequest request) throws IOException {
        requireNoQuery(request);
        locations.publish(actor.getId(), assignmentId, readSample(request));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private Sample readSample(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new Rejection(CONTENT_TOO_LARGE, "tracking.body-too-large", "La petición es demasiado grande.");
        }
        try {
            JsonNode node = json.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readTree(body);
            if (node == null || !node.isObject() || node.size() != 5 || !node.path("sampledAt").isString()) {
                throw invalidBody();
            }
            var sequence = node.path("sequence");
            if (!sequence.isIntegralNumber() || !sequence.canConvertToLong()
                    || sequence.longValue() < 1 || sequence.longValue() > MAX_SEQUENCE) {
                throw invalidBody();
            }
            String time = node.path("sampledAt").stringValue();
            if (!SAMPLE_TIME.matcher(time).matches()) {
                throw invalidBody();
            }
            var sampledAt = OffsetDateTime.parse(time).toInstant();
            double accuracy = number(node.path("accuracyMeters"), 0, 1000);
            if (accuracy == 0) {
                throw invalidBody();
            }
            return new Sample(number(node.path("latitude"), -90, 90), number(node.path("longitude"), -180, 180),
                    accuracy, sequence.longValue(), sampledAt);
        } catch (JacksonException | DateTimeParseException invalid) {
            throw invalidBody();
        }
    }

    private static double number(JsonNode node, int min, int max) {
        if (!node.isNumber() || !Double.isFinite(node.doubleValue())
                || node.decimalValue().compareTo(BigDecimal.valueOf(min)) < 0
                || node.decimalValue().compareTo(BigDecimal.valueOf(max)) > 0) {
            throw invalidBody();
        }
        double value = node.doubleValue();
        return value == 0 ? 0 : value;
    }

    private static void requireNoQuery(HttpServletRequest request) {
        if (request.getQueryString() != null) {
            throw invalidParameters();
        }
    }

    private static <T> ResponseEntity<T> privateResponse(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    @ExceptionHandler(Rejection.class)
    ResponseEntity<ProblemDetail> rejected(Rejection error) {
        return problem(error.status(), error.code(), error.getMessage());
    }

    @ExceptionHandler({HandlerMethodValidationException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> invalidParameter() {
        return rejected(invalidParameters());
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> forbidden() {
        return problem(FORBIDDEN, "access.forbidden", "Tu cuenta no tiene permiso para esta operación.");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> failed(Exception error) {
        var response = problem(INTERNAL_SERVER_ERROR, "tracking.failed", "No se pudo completar la operación.");
        // Parser and database exception details can contain coordinates.
        log.error("Error en el seguimiento: {} (traceId={})", error.getClass().getSimpleName(),
                response.getBody().getProperties().get("traceId"));
        return response;
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String message) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, message);
        problem.setType(URI.create("urn:luxury:problem:" + code));
        problem.setProperty("code", code);
        problem.setProperty("traceId", UUID.randomUUID().toString().replace("-", ""));
        var response = ResponseEntity.status(status).cacheControl(CacheControl.noStore());
        if (status == TOO_MANY_REQUESTS) {
            response.header(RETRY_AFTER, Integer.toString(SEND_INTERVAL_SECONDS));
        }
        return response.body(problem);
    }

    private static Rejection invalidBody() {
        return new Rejection(BAD_REQUEST, "request.invalid-body", "El cuerpo de la petición no es válido.");
    }

    private static Rejection invalidParameters() {
        return new Rejection(BAD_REQUEST, "request.validation-error", "Revisa los parámetros de la petición.");
    }
}
