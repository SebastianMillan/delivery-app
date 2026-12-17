package com.deliverysl.luxurydelivery.user.mapper;

import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import com.deliverysl.luxurydelivery.user.dto.CreateEmployeeDTO;
import com.deliverysl.luxurydelivery.user.dto.EmployeeDTO;
import com.deliverysl.luxurydelivery.user.model.Employee;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumSet;

@Component
public class EmployeeMapper {

    public EmployeeDTO toDto(Employee employee){
        return new EmployeeDTO(
                employee.getId(),
                employee.getName(),
                employee.getSurnames(),
                employee.getDni(),
                employee.getRestaurant().getName(),
                employee.isBoss(),
                employee.getOrderList().size(),
                employee.isActive()
        );
    }

    public Employee toEntity(EmployeeDTO employeeDTO, Restaurant restaurant){
        return Employee.builder()
                .id(employeeDTO.id())
                .name(employeeDTO.name())
                .surnames(employeeDTO.surname())
                .dni(employeeDTO.dni())
                .restaurant(restaurant)
                .isBoss(employeeDTO.isBoss())
                .orderList(new ArrayList<>())
                .build();
    }

    public Employee toEntity(CreateEmployeeDTO createEmployeeDTO,Restaurant restaurant){
        return Employee.builder()
                .username(createEmployeeDTO.email())
                .roles(EnumSet.of(UserRole.EMPLOYEE))
                .name(createEmployeeDTO.name())
                .surnames(createEmployeeDTO.surname())
                .email(createEmployeeDTO.email())
                .avatar(createEmployeeDTO.avatar())
                .restaurant(restaurant)
                .isBoss(createEmployeeDTO.isBoss())
                .orderList(new ArrayList<>())
                .build();
    }

}
