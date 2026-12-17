package com.deliverysl.luxurydelivery.user.controller;

import com.deliverysl.luxurydelivery.user.dto.CreateEmployeeDTO;
import com.deliverysl.luxurydelivery.user.dto.EmployeeDTO;
import com.deliverysl.luxurydelivery.user.mapper.EmployeeMapper;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.service.EmployeeService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/employee")
public class EmployeeController implements EmployeeControllerSwagger{

    private final EmployeeService employeeService;
    private final EmployeeMapper employeeMapper;

    @PostMapping
    @Override
    public ResponseEntity<EmployeeDTO> create(@RequestBody CreateEmployeeDTO createEmployeeDTO,
                                              @AuthenticationPrincipal User actor) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(employeeMapper.toDto(employeeService.create(actor.getId(), createEmployeeDTO)));
    }

    @PutMapping("/{id:[0-9]+}")
    @Override
    public ResponseEntity<EmployeeDTO> edit(@RequestBody CreateEmployeeDTO createEmployeeDTO, @PathVariable Long id,
                                            @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(employeeMapper.toDto(employeeService.edit(actor.getId(), createEmployeeDTO, id)));
    }
}
