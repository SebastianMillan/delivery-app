package com.deliverysl.luxurydelivery.geo.controller;

import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Eligible;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Ineligible;
import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage;
import com.deliverysl.luxurydelivery.geo.service.SandboxVerifiedAddresses;
import com.deliverysl.luxurydelivery.geo.service.SandboxVerifiedAddresses.Ambiguous;
import com.deliverysl.luxurydelivery.geo.service.SandboxVerifiedAddresses.Fixture;
import com.deliverysl.luxurydelivery.geo.service.SandboxVerifiedAddresses.Unavailable;
import com.deliverysl.luxurydelivery.geo.service.SandboxVerifiedAddresses.Verified;
import com.deliverysl.luxurydelivery.restaurant.repository.RestaurantRepository;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtTokenException;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.user.model.AccessPermission.CHECKOUT_WRITE;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT;

@RestController
@Profile("postgres & geo-sandbox")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class VerifiedAddressController {

    private final SandboxVerifiedAddresses addresses;
    private final VerifiedDeliveryCoverage coverage;
    private final RestaurantRepository restaurants;
    private final AccessScopeService access;

    @PostMapping("/api/v1/addresses")
    @Operation(operationId = "verifyAddress", summary = "Verificar una dirección sintética de reparto")
    public ResponseEntity<?> verify(@Parameter(hidden = true) @AuthenticationPrincipal User actor,
                                    @Valid @RequestBody AddressRequest request) {
        if (!canUseAddresses(actor)) {
            return forbidden();
        }
        return switch (addresses.verify(request.fixture(), actor.getId())) {
            case Verified verified -> {
                var address = verified.address();
                yield ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                        .body(new AddressResponse(address.addressId(), address.street(), address.city(),
                                address.postalCode(), address.instructions(),
                                new RouteEstimate(verified.minimumMinutes(), verified.maximumMinutes())));
            }
            case Ambiguous ambiguous -> {
                var problem = problem(UNPROCESSABLE_CONTENT, "geo.address-ambiguous",
                        "Selecciona un candidato y vuelve a verificar la dirección.");
                problem.setProperty("candidates", ambiguous.candidates());
                yield respond(problem);
            }
            case Unavailable failure -> switch (failure) {
                case GEOCODER_UNAVAILABLE -> respond(problem(UNPROCESSABLE_CONTENT, "geo.geocoder-unavailable",
                        "No se pudo verificar el destino. Inténtalo de nuevo o selecciona otra dirección."));
                case ROUTE_UNAVAILABLE -> respond(problem(UNPROCESSABLE_CONTENT, "geo.route-unavailable",
                        "No se pudo estimar una ruta. Selecciona otra dirección y vuelve a comprobarla."));
            };
        };
    }

    @PostMapping("/api/v1/coverage/checks")
    @Operation(operationId = "checkCoverage", summary = "Consultar cobertura para una dirección verificada propia")
    public ResponseEntity<?> check(@Parameter(hidden = true) @AuthenticationPrincipal User actor,
                                   @Valid @RequestBody CoverageRequest request) {
        if (!canUseAddresses(actor)) {
            return forbidden();
        }
        long restaurantId;
        try {
            restaurantId = Long.parseLong(request.restaurantId());
        } catch (NumberFormatException ignored) {
            return respond(problem(UNPROCESSABLE_CONTENT, "geo.invalid-restaurant", "El identificador no es válido."));
        }
        var address = addresses.resolve(request.addressId(), actor.getId());
        if (address.isEmpty() || !restaurants.existsById(restaurantId)) {
            return respond(problem(NOT_FOUND, "geo.destination-not-found", "Dirección o restaurante no disponible."));
        }

        var result = switch (coverage.check(restaurantId, address.get().point(), Instant.now())) {
            case Eligible available -> new Covered(true, "EUR", available.tariff().fee().movePointRight(2).longValueExact(),
                    available.tariff().minimumSubtotal().movePointRight(2).longValueExact(),
                    new Window(available.estimatedFrom(), available.estimatedUntil()));
            case Ineligible unavailable -> new NotCovered(false, unavailable.reason().name());
        };
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class})
    ResponseEntity<ProblemDetail> badRequest() {
        return respond(problem(BAD_REQUEST, "request.invalid-body", "El cuerpo de la petición no es válido."));
    }

    private boolean canUseAddresses(User actor) {
        if (actor == null) {
            throw new JwtTokenException("Session is no longer active");
        }
        return access.permitsGlobally(actor.getId(), CHECKOUT_WRITE);
    }

    private static ResponseEntity<ProblemDetail> forbidden() {
        return respond(problem(FORBIDDEN, "access.forbidden", "Tu cuenta no tiene permiso para esta operación."));
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("urn:luxury:problem:" + code.replace('.', ':')));
        problem.setProperty("code", code);
        problem.setProperty("traceId", UUID.randomUUID().toString().replace("-", ""));
        return problem;
    }

    private static ResponseEntity<ProblemDetail> respond(ProblemDetail problem) {
        return ResponseEntity.of(problem).cacheControl(CacheControl.noStore()).build();
    }

    public record AddressRequest(@NotNull Fixture fixture) {
        @JsonAnySetter
        void rejectUnknown(String field, Object value) {
            throw new IllegalArgumentException("Only a synthetic fixture is allowed");
        }
    }

    public record CoverageRequest(@NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String restaurantId,
                                  @NotNull UUID addressId) {
        @JsonAnySetter
        void rejectUnknown(String field, Object value) {
            throw new IllegalArgumentException("Only restaurant and address IDs are allowed");
        }
    }

    public record AddressResponse(UUID addressId, String street, String city, String postalCode, String instructions,
                                  RouteEstimate routeEstimate) {}
    public record RouteEstimate(int minimumMinutes, int maximumMinutes) {}
    public record Covered(boolean eligible, String currency, long deliveryFeeMinor, long minimumSubtotalMinor, Window window) {}
    public record NotCovered(boolean eligible, String reason) {}
    public record Window(Instant startsAt, Instant endsAt) {}
}
