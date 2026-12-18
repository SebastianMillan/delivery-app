package com.deliverysl.luxurydelivery.messaging.controller;

import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.CurrentAssignment;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.Page;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.Send;
import com.deliverysl.luxurydelivery.messaging.service.AssignmentChatException;
import com.deliverysl.luxurydelivery.messaging.service.AssignmentChatService;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name = "bearerAuth")
@Profile("postgres & dispatch & assignment-chat")
@RequiredArgsConstructor
@Slf4j
public class AssignmentChatController {
    private static final String MESSAGES = "/assignments/{assignmentId}/messages";
    private static final int MAX_BODY_BYTES = 16 * 1024;
    private final AssignmentChatService chat;
    private final JsonMapper json;

    @GetMapping("/orders/{orderId}/chat-assignment")
    @Operation(operationId = "getOrderChatAssignment", summary = "Consultar el hilo vigente de un pedido propio")
    public ResponseEntity<CurrentAssignment> current(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor, @PathVariable @Positive long orderId) {
        return privateResponse(chat.current(actor.getId(), orderId));
    }

    @GetMapping(MESSAGES)
    @Operation(operationId = "listAssignmentMessages", summary = "Consultar mensajes de la asignación vigente")
    public ResponseEntity<Page> history(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String assignmentId,
            @RequestParam(defaultValue = "0") @Min(0) @Max(MAX_THREAD_MESSAGES) int after,
            @RequestParam(defaultValue = "20") @Min(1) @Max(MAX_PAGE_SIZE) int limit) {
        return privateResponse(chat.history(actor.getId(), assignmentId(assignmentId), after, limit));
    }

    @PostMapping(path = MESSAGES, consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "sendAssignmentMessage", summary = "Enviar un mensaje de texto idempotente",
            requestBody = @RequestBody(required = true, content = @Content(schema = @Schema(implementation = Send.class))))
    public ResponseEntity<AssignmentMessage> send(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String assignmentId,
            HttpServletRequest request) throws IOException {
        return privateResponse(chat.send(actor.getId(), assignmentId(assignmentId), readMessage(request)));
    }

    private Send readMessage(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new AssignmentChatException(CONTENT_TOO_LARGE, "messaging.body-too-large", "La petición es demasiado grande.");
        }
        JsonNode node;
        try {
            node = json.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
        } catch (JacksonException invalid) {
            throw invalidBody();
        }
        if (node == null || !node.isObject() || node.size() != 2 || !node.path("clientMessageId").isString()
                || !node.path("text").isString()) {
            throw invalidBody();
        }
        String text = node.path("text").stringValue();
        if (text.codePointCount(0, text.length()) > MAX_TEXT_LENGTH
                || text.codePoints().allMatch(c -> c == 0xfeff || Character.isWhitespace(c) || Character.isSpaceChar(c))
                || text.codePoints().anyMatch(AssignmentChatController::invalidTextCharacter)) {
            throw invalidBody();
        }
        UUID clientMessageId = canonicalId(node.path("clientMessageId").stringValue());
        if (clientMessageId == null) {
            throw invalidBody();
        }
        return new Send(clientMessageId, text);
    }

    private static boolean invalidTextCharacter(int c) {
        return (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)
                || (Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t');
    }

    private static UUID canonicalId(String raw) {
        try {
            UUID id = UUID.fromString(raw);
            return id.toString().equalsIgnoreCase(raw) ? id : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private UUID assignmentId(String raw) {
        UUID id = canonicalId(raw);
        if (id == null) {
            throw invalidParameters();
        }
        return id;
    }

    private static <T> ResponseEntity<T> privateResponse(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    @ExceptionHandler(AssignmentChatException.class)
    ResponseEntity<ProblemDetail> rejected(AssignmentChatException error) {
        return problem(error.getStatus(), error.getCode(), error.getMessage());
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
        var response = problem(INTERNAL_SERVER_ERROR, "messaging.failed", "No se pudo completar la operación.");
        // Parser and database exception details can contain private text.
        log.error("Error en el chat: {} (traceId={})", error.getClass().getSimpleName(),
                response.getBody().getProperties().get("traceId"));
        return response;
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String message) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, message);
        problem.setType(URI.create("urn:luxury:problem:" + code));
        problem.setProperty("code", code);
        problem.setProperty("traceId", UUID.randomUUID().toString().replace("-", ""));
        return ResponseEntity.of(problem).cacheControl(CacheControl.noStore()).build();
    }

    private static AssignmentChatException invalidBody() {
        return new AssignmentChatException(BAD_REQUEST, "request.invalid-body", "El cuerpo de la petición no es válido.");
    }

    private static AssignmentChatException invalidParameters() {
        return new AssignmentChatException(BAD_REQUEST, "request.validation-error", "Revisa los parámetros de la petición.");
    }
}
