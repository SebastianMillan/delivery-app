package com.deliverysl.luxurydelivery.user.controller;

import com.deliverysl.luxurydelivery.security.jwt.access.JwtTokenException;
import com.deliverysl.luxurydelivery.user.dto.MeResponse;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class MeController {
    public static final String PATH = "/api/v1/me";

    private final AccessScopeService access;

    @GetMapping(PATH)
    @Operation(operationId = "getMe", summary = "Consultar identidad y ámbitos de la sesión")
    @ApiResponse(responseCode = "200", description = "Identidad y permisos efectivos")
    @ApiResponse(responseCode = "401", description = "Sesión ausente, expirada o inválida")
    public ResponseEntity<MeResponse> getMe(@Parameter(hidden = true) @AuthenticationPrincipal User actor) {
        if (actor == null) {
            throw new JwtTokenException("Session is no longer active");
        }
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(MeResponse.from(access.resolve(actor.getId())));
        } catch (AccessDeniedException e) {
            throw new JwtTokenException("Session is no longer active");
        }
    }
}
