package com.deliverysl.luxurydelivery.dispatch.controller;

import com.deliverysl.luxurydelivery.dispatch.service.DispatchException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.net.URI;
import java.util.UUID;

@RestControllerAdvice(assignableTypes = {DispatchController.class, DeliveryAssignmentController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
class DispatchProblemHandler {
    @ExceptionHandler(DispatchException.class)
    public ResponseEntity<ProblemDetail> handleDispatch(DispatchException ex) {
        var problem = ProblemDetail.forStatusAndDetail(ex.status(), ex.getMessage());
        problem.setType(URI.create("urn:luxury:problem:" + ex.code().replace(".", ":")));
        problem.setProperty("code", ex.code());
        problem.setProperty("traceId", UUID.randomUUID().toString().replace("-", ""));
        return ResponseEntity.of(problem).cacheControl(CacheControl.noStore()).build();
    }
}
