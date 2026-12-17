package com.deliverysl.luxurydelivery.user.mapper;

import com.deliverysl.luxurydelivery.user.dto.CreateRiderDTO;
import com.deliverysl.luxurydelivery.user.dto.RiderDTO;
import com.deliverysl.luxurydelivery.user.model.Rider;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.EnumSet;

@Component
@RequiredArgsConstructor
public class RiderMapper {

    public RiderDTO toDto(Rider rider){
        return new RiderDTO(
                rider.getId(),
                rider.getName(),
                rider.getSurnames(),
                rider.getEmail(),
                rider.getDni(),
                rider.getLocation(),
                rider.isActive()
        );
    }

    public Rider toEntity(RiderDTO riderDTO){
        return Rider.builder()
                .id(riderDTO.id())
                .name(riderDTO.name())
                .surnames(riderDTO.surname())
                .email(riderDTO.email())
                .dni(riderDTO.dni())
                .location(riderDTO.location())
                .build();
    }

    public Rider toEntity(CreateRiderDTO createRiderDTO){
        return Rider.builder()
                .username(createRiderDTO.email())
                .roles(EnumSet.noneOf(UserRole.class))
                .name(createRiderDTO.name())
                .surnames(createRiderDTO.surname())
                .email(createRiderDTO.email())
                .avatar(createRiderDTO.avatar())
                .dni(createRiderDTO.dni())
                .location(createRiderDTO.location())
                .build();
    }
}
