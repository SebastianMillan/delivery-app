package com.deliverysl.luxurydelivery.user.mapper;

import com.deliverysl.luxurydelivery.user.dto.ClientDTO;
import com.deliverysl.luxurydelivery.user.dto.CreateClientDTO;
import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.EnumSet;

@Component
@RequiredArgsConstructor
public class ClientMapper {

    public ClientDTO toDto(Client client){
        return new ClientDTO(
                client.getId(),
                client.getName(),
                client.getSurnames(),
                client.getEmail(),
                client.getAddress(),
                client.isActive()
        );
    }

    public Client toEntity(ClientDTO clientDTO){
        return Client.builder()
                .id(clientDTO.id())
                .name(clientDTO.name())
                .surnames(clientDTO.surnames())
                .email(clientDTO.email())
                .address(clientDTO.adress())
                .build();
    }

    public Client toEntity(CreateClientDTO createClientDTO){
        return Client.builder()
                .username(createClientDTO.email())
                .roles(EnumSet.of(UserRole.CLIENT))
                .name(createClientDTO.name())
                .surnames(createClientDTO.surname())
                .email(createClientDTO.email())
                .avatar(createClientDTO.avatar())
                .address(createClientDTO.address())
                .build();
    }
}
