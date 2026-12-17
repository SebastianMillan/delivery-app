package com.deliverysl.luxurydelivery.notifications.controller;

import com.deliverysl.luxurydelivery.notifications.dto.OrderNotice;
import com.deliverysl.luxurydelivery.notifications.service.OrderNoticeService;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("postgres & notifications")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class OrderNoticeController {
    private final OrderNoticeService notices;

    @GetMapping("/api/v1/notifications")
    @Operation(operationId = "listMyOrderNotices", summary = "Consultar avisos de pedidos propios y activos")
    public ResponseEntity<OrderNotice.Page> listMine(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(notices.listMine(actor.getId(), page, size));
    }
}
