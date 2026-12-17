package com.deliverysl.luxurydelivery.catalog.controller;

import com.deliverysl.luxurydelivery.catalog.dto.CatalogEdit;
import com.deliverysl.luxurydelivery.catalog.service.AdminCatalogService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
@RequestMapping("/admin/catalog/{section}/{id}")
@SecurityRequirement(name = "bearerAuth")
public class AdminCatalogController {

    private final AdminCatalogService service;

    @GetMapping
    @Operation(summary = "Consultar los datos editables de un registro del catálogo")
    public CatalogEdit findEditable(@PathVariable String section, @PathVariable long id) {
        return service.findEditable(section, id);
    }

    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Editar los datos de un registro del catálogo")
    public void edit(@PathVariable String section, @PathVariable long id, @Valid @RequestBody CatalogEdit fields) {
        service.edit(section, id, fields);
    }

    @PutMapping("/deactivate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Desactivar un registro conservando sus relaciones")
    public void deactivate(@PathVariable String section, @PathVariable long id) {
        service.deactivate(section, id);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Eliminar definitivamente un registro sin dependencias")
    public void delete(@PathVariable String section, @PathVariable long id) {
        service.delete(section, id);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ProblemDetail handleStatus(ResponseStatusException exception) {
        return exception.getBody();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Revisa los valores del formulario.");
    }

    @ExceptionHandler({ConstraintViolationException.class, DataIntegrityViolationException.class})
    public ProblemDetail handleConflict() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "La operación entra en conflicto con otro registro del catálogo.");
    }
}
