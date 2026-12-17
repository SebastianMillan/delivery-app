package com.deliverysl.luxurydelivery.user.service;

import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import com.deliverysl.luxurydelivery.restaurant.service.RestaurantService;
import com.deliverysl.luxurydelivery.security.jwt.refresh.RefreshTokenService;
import com.deliverysl.luxurydelivery.user.dto.CreateEmployeeDTO;
import com.deliverysl.luxurydelivery.user.exception.PasswordNotMatchException;
import com.deliverysl.luxurydelivery.user.exception.UserNotFoundException;
import com.deliverysl.luxurydelivery.user.mapper.EmployeeMapper;
import com.deliverysl.luxurydelivery.user.model.AccessRole;
import com.deliverysl.luxurydelivery.user.model.Employee;
import com.deliverysl.luxurydelivery.user.repository.EmployeeRepository;
import com.deliverysl.luxurydelivery.utils.BaseServiceImpl;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class EmployeeService extends BaseServiceImpl<Employee,Long> {

    private final EmployeeMapper employeeMapper;
    private final RestaurantService restaurantService;
    private final EmployeeRepository employeeRepository;
    private final PasswordEncoder passwordEncoder;
    private final RefreshTokenService sessions;
    private final AccessScopeService access;

    @Transactional
    public Employee create(Long actorId, CreateEmployeeDTO createEmployeeDTO){

        if (!createEmployeeDTO.password().equals(createEmployeeDTO.confirmPassword())){
            throw new PasswordNotMatchException();
        }

        Restaurant restaurant = restaurantService.findByIdOrThrow(createEmployeeDTO.idRestaurant());
        Employee employee = employeeMapper.toEntity(createEmployeeDTO,restaurant);
        employee.setPassword(passwordEncoder.encode(createEmployeeDTO.password()));
        Employee saved = save(employee);
        if (restaurant.getId() != DefaultsIds.DEFAULT_RESTAURANT_ID) {
            access.grantMembership(actorId, saved.getId(), restaurant.getId(), AccessRole.KITCHEN);
        }
        return saved;
    }

    @Transactional
    public Employee edit(Long actorId, CreateEmployeeDTO createEmployeeDTO, Long id){

        if (!createEmployeeDTO.password().equals(createEmployeeDTO.confirmPassword())){
            throw new PasswordNotMatchException();
        }

        Restaurant restaurant = restaurantService.findByIdOrThrow(createEmployeeDTO.idRestaurant());

        return findOptionalById(id).map(employee -> {
            Restaurant previous = employee.getRestaurant();
            if (previous != null && previous.getId() != DefaultsIds.DEFAULT_RESTAURANT_ID) {
                if (restaurant.getId() == DefaultsIds.DEFAULT_RESTAURANT_ID) {
                    access.revokeMembership(actorId, id, previous.getId(), AccessRole.KITCHEN);
                } else if (!restaurant.getId().equals(previous.getId())) {
                    access.moveMembership(actorId, id, previous.getId(), restaurant.getId(), AccessRole.KITCHEN);
                }
            }
            employee.setName(createEmployeeDTO.name());
            employee.setSurnames(createEmployeeDTO.surname());
            employee.setEmail(createEmployeeDTO.email());
            employee.setPassword(passwordEncoder.encode(createEmployeeDTO.password()));
            employee.setCredentialsNonExpired(true);
            employee.setLastPasswordChangeAt(LocalDateTime.now());
            sessions.deleteByUser(employee);
            employee.setAvatar(createEmployeeDTO.avatar());
            employee.setRestaurant(restaurant);
            employee.setBoss(createEmployeeDTO.isBoss());
            return save(employee);
                }
        ).orElseThrow(() -> new UserNotFoundException(id));
    }

    public List<Employee> findAllByRestaurantId(Long restaurantId){
        return employeeRepository.findByRestaurant_id(restaurantId);
    }
}
