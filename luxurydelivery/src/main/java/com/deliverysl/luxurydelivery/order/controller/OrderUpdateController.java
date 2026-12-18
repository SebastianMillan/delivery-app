package com.deliverysl.luxurydelivery.order.controller;

import com.deliverysl.luxurydelivery.order.service.OrderUpdateStream;
import com.deliverysl.luxurydelivery.user.controller.BrowserSessionController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.cors.CorsUtils;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@Profile("postgres & events & order-updates")
@RequiredArgsConstructor
@SecurityScheme(name = "browserSessionCookie", type = SecuritySchemeType.APIKEY,
        in = SecuritySchemeIn.COOKIE, paramName = BrowserSessionController.COOKIE)
@SecurityRequirement(name = "browserSessionCookie")
public class OrderUpdateController {
    public static final String PATH = BrowserSessionController.PATH + "/order-updates/{restaurantId}";

    private final OrderUpdateStream updates;

    @Operation(operationId = "streamOrderUpdates", summary = "Señal de invalidación de los pedidos de una sede",
            description = "EventSource same-origin con cookie de sesión web. Releer los pedidos por REST al recibir orders-invalidated.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Flujo SSE de invalidaciones y heartbeats",
                            content = @Content(mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                                    schema = @Schema(implementation = String.class))),
                    @ApiResponse(responseCode = "400", description = "ID de sede inválido o parámetros de consulta", content = @Content),
                    @ApiResponse(responseCode = "401", description = "Sesión web no disponible", content = @Content),
                    @ApiResponse(responseCode = "403", description = "Origen o sede fuera del ámbito", content = @Content),
                    @ApiResponse(responseCode = "429", description = "Límite de conexiones alcanzado", content = @Content),
                    @ApiResponse(responseCode = "503", description = "Réplica cerrando conexiones", content = @Content)})
    @GetMapping(path = PATH, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> subscribe(
            @PathVariable String restaurantId,
            @Parameter(hidden = true) @CookieValue(name = BrowserSessionController.COOKIE, required = false) String cookie,
            @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId,
            HttpServletRequest request) {
        if (!HttpMethod.GET.matches(request.getMethod())) {
            throw new ResponseStatusException(HttpStatus.METHOD_NOT_ALLOWED);
        }
        // EventSource sends Fetch Metadata even when a same-origin GET omits Origin.
        if (!"same-origin".equals(request.getHeader("Sec-Fetch-Site")) || CorsUtils.isCorsRequest(request)) {
            throw new AccessDeniedException("La señal requiere una solicitud del mismo origen.");
        }
        if (request.getQueryString() != null || !restaurantId.matches("[1-9][0-9]{0,18}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        long site;
        try {
            site = Long.parseLong(restaurantId);
        } catch (NumberFormatException ignored) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).cacheControl(CacheControl.noStore())
                .header("X-Accel-Buffering", "no").body(updates.subscribe(cookie, site, lastEventId));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ProblemDetail> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore())
                .body(ProblemDetail.forStatus(HttpStatus.UNAUTHORIZED));
    }

    @ExceptionHandler({AsyncRequestNotUsableException.class, AsyncRequestTimeoutException.class})
    public void streamClosed() {
        // The stream is closing; no error body can be written to it.
    }
}
