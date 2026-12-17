package com.deliverysl.luxurydelivery.error;

import com.deliverysl.luxurydelivery.allergen.exception.AllergenNotFoundException;
import com.deliverysl.luxurydelivery.catalog.controller.CatalogManagementController;
import com.deliverysl.luxurydelivery.category.exception.CategoryNotFoundException;
import com.deliverysl.luxurydelivery.order.exception.OrderNotFoundException;
import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.orderline.exception.OrderlineNotFoundException;
import com.deliverysl.luxurydelivery.product.exception.ProductNotFoundException;
import com.deliverysl.luxurydelivery.restaurant.exception.ProtectedRestaurantException;
import com.deliverysl.luxurydelivery.restaurant.exception.RestaurantNotFoundException;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtTokenException;
import com.deliverysl.luxurydelivery.type.exception.ProtectedTypeException;
import com.deliverysl.luxurydelivery.type.exception.TypeNotFoundException;
import com.deliverysl.luxurydelivery.user.exception.PasswordNotMatchException;
import com.deliverysl.luxurydelivery.user.exception.UserNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.TypeMismatchException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    @Value("${app.error.base-url}")
    //Dejo esto comentado porque si no, no me funciona en mi pc
    //@Value("${app.error.base-url:http://localhost:8080}")
    private String errorBaseUrl;

    @ExceptionHandler(JwtTokenException.class)
    public ResponseEntity<ProblemDetail> handleInvalidSession(HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED,
                "La sesión no está disponible.");
        if (isV1(request)) {
            problem.setType(URI.create("urn:luxury:problem:auth:session-required"));
            problem.setTitle("Sesión requerida");
            problem.setProperty("code", "auth.session-required");
            problem.setProperty("traceId", UUID.randomUUID().toString().replace("-", ""));
            return ResponseEntity.of(problem).cacheControl(CacheControl.noStore()).build();
        }
        return ResponseEntity.of(problem).build();
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail handleAccessDenied(HttpServletRequest req) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN,
                "Tu cuenta no tiene permiso para esta operación.");
        enrich(problem, req, "access.forbidden");
        return problem;
    }

    @ExceptionHandler({Exception.class, RuntimeException.class})
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest req) {
        if (ex instanceof TypeMismatchException && isV1(req)) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Revisa los parámetros de la petición.");
            enrich(problem, req, "request.validation-error");
            return ResponseEntity.of(problem).build();
        }
        if (ex instanceof ErrorResponse error) {
            ProblemDetail problem = error.getBody();
            if (isCatalogV1(req)) {
                enrich(problem, req, switch (problem.getStatus()) {
                    case 400 -> "request.validation-error";
                    case 404 -> "catalog.not-found";
                    case 409 -> "catalog.not-publishable";
                    case 422 -> "catalog.invalid-allergens";
                    default -> "catalog.request-failed";
                });
            } else if (isV1(req)) {
                enrich(problem, req, "request.invalid");
            }
            return ResponseEntity.status(error.getStatusCode()).headers(error.getHeaders()).body(problem);
        }
        log.error("Error inesperado en {}: {}", req.getRequestURI(), ex.getMessage(), ex);

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
        problem.setTitle("Error interno del servidor");
        problem.setDetail("Ha ocurrido un error inesperado. Inténtalo más tarde.");
        enrich(problem, req, "error_interno");
        return ResponseEntity.of(problem).build();
    }

    @ExceptionHandler(OrderWorkflowException.class)
    public ProblemDetail handleOrderWorkflow(OrderWorkflowException ex, HttpServletRequest req) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(ex.getStatus(), ex.getMessage());
        enrich(problem, req, ex.getCode());
        return problem;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(HttpServletRequest req) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "El cuerpo de la petición no es válido.");
        enrich(problem, req, "request.invalid-body");
        return problem;
    }

    @ExceptionHandler({MethodArgumentNotValidException.class})
    public ProblemDetail handleMethodArgumentNotValid(MethodArgumentNotValidException ex,HttpServletRequest req){
        log.warn("400 Bad Request {} - {} validation errors", req.getRequestURI(), ex.getErrorCount());

        //Extrae errores campo a campo
        Map<String, List<String>> fieldErrors = ex.getBindingResult().getFieldErrors().stream()
                .collect(Collectors.groupingBy(
                        FieldError::getField, //Nombre del campo
                        Collectors.mapping(DefaultMessageSourceResolvable::getDefaultMessage, Collectors.toList())//Mensaje de error
                ));

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        problem.setTitle("Invalid data");
        problem.setDetail("Validation errors found in the request body");
        problem.setProperty("fields",fieldErrors);
        enrich(problem,req,"request.validation-error");
        return problem;

    }


    @ExceptionHandler(RestaurantNotFoundException.class)
    public ProblemDetail handleRestaurantNotFound(RestaurantNotFoundException ex, HttpServletRequest req) {
        log.warn("404 Not Found {} - {}", req.getRequestURI(), ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
        problem.setTitle("Restaurant not found");
        problem.setDetail(ex.getMessage());
        enrich(problem, req, "restaurant.not-found");
        return problem;
    }

    @ExceptionHandler(ProtectedRestaurantException.class)
    public ProblemDetail handleProtectedRestaurant(ProtectedRestaurantException ex, HttpServletRequest req){
        log.warn("403 Forbidden {} - {}",req.getRequestURI(),ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.FORBIDDEN);
        problem.setTitle("Protected restaurant");
        problem.setDetail(ex.getMessage());
        enrich(problem,req,"restaurant.protected-delete-forbidden");

        return problem;
    }

    @ExceptionHandler(TypeNotFoundException.class)
    public ProblemDetail handleTypeNotFound(TypeNotFoundException ex,HttpServletRequest req){
        log.warn("404 Not Found {} - {}",req.getRequestURI(),ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
        problem.setTitle("Type not found");
        problem.setDetail(ex.getMessage());
        enrich(problem,req,"type.not-found");
        return problem;

    }

    @ExceptionHandler(ProtectedTypeException.class)
    public ProblemDetail handleProtectedType(ProtectedTypeException ex, HttpServletRequest req){
        log.warn("403 Forbidden {} - {}",req.getRequestURI(),ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.FORBIDDEN);
        problem.setTitle("Protected type");
        problem.setDetail(ex.getMessage());
        enrich(problem,req,"type.protected-delete-forbidden");

        return problem;
    }

    @ExceptionHandler(UserNotFoundException.class)
    public ProblemDetail handleUserNotFound(UserNotFoundException ex,HttpServletRequest req){
        log.warn("404 Not Found {} - {}",req.getRequestURI(),ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
        problem.setTitle("User not found");
        problem.setDetail(ex.getMessage());
        enrich(problem,req,"user.not-found");
        return problem;

    }

    @ExceptionHandler(PasswordNotMatchException.class)
    public ProblemDetail handlePasswordNotMatch(PasswordNotMatchException ex,HttpServletRequest req){
        log.warn("400 Bad Request {} - {}",req.getRequestURI(),ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        problem.setTitle("Password and ConfirmPassword do not match");
        problem.setDetail(ex.getMessage());
        enrich(problem,req,"password.do-not-match");

        return problem;
    }

    @ExceptionHandler(ProductNotFoundException.class)
    public ProblemDetail handleProductNotFound(ProductNotFoundException ex,HttpServletRequest req){

        log.warn("404 Not Found {} - {}",req.getRequestURI(),ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
        problem.setTitle("Product not found");
        problem.setDetail(ex.getMessage());
        enrich(problem,req,"product.not-found");

        return problem;
    }

    @ExceptionHandler(OrderlineNotFoundException.class)
    public ProblemDetail handleOrderlineNotFound(OrderlineNotFoundException ex, HttpServletRequest req){

        log.warn("404 Not Found {} - {}",req.getRequestURI(),ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
        problem.setTitle("Orderline not found");
        problem.setDetail(ex.getMessage());
        enrich(problem,req,"Orderline.not-found");

        return problem;
    }

    @ExceptionHandler(OrderNotFoundException.class)
    public ProblemDetail handleOrderNotFound(OrderNotFoundException ex, HttpServletRequest req){

        log.warn("404 Not Found {} - {}",req.getRequestURI(),ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
        problem.setTitle("Order not found");
        problem.setDetail(ex.getMessage());
        enrich(problem,req,"Order.not-found");

        return problem;
    }

    @ExceptionHandler(CategoryNotFoundException.class)
    public ProblemDetail handleCategoryNotFound(CategoryNotFoundException ex, HttpServletRequest req){

        log.warn("404 Not Found {} - {}",req.getRequestURI(),ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
        problem.setTitle("Category not found");
        problem.setDetail(ex.getMessage());
        enrich(problem,req,"Category.not-found");

        return problem;
    }

    @ExceptionHandler(AllergenNotFoundException.class)
    public ProblemDetail handleAllergenNotFound(AllergenNotFoundException ex, HttpServletRequest req){

        log.warn("404 Not Found {} - {}",req.getRequestURI(),ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
        problem.setTitle("Allergen not found");
        problem.setDetail(ex.getMessage());
        enrich(problem,req,"Allergen.not-found");

        return problem;
    }

    private void enrich(ProblemDetail problem, HttpServletRequest req, String code) {
        problem.setType(URI.create(errorBaseUrl + URI.create(req.getRequestURI())));
        problem.setInstance(URI.create(req.getRequestURI()));
        problem.setProperty("timestamp", OffsetDateTime.now());
        problem.setProperty("code", code);
        if (isV1(req)) {
            problem.setProperty("traceId", UUID.randomUUID().toString().replace("-", ""));
        }
    }

    private boolean isCatalogV1(HttpServletRequest request) {
        return CatalogManagementController.matchesPath(request.getRequestURI().substring(request.getContextPath().length()));
    }

    private boolean isV1(HttpServletRequest request) {
        return request.getRequestURI().startsWith(request.getContextPath() + "/api/v1/");
    }
}
