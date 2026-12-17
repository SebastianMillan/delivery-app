package com.deliverysl.luxurydelivery.user.service;

import com.deliverysl.luxurydelivery.security.jwt.refresh.RefreshTokenService;
import com.deliverysl.luxurydelivery.user.dto.CreateRiderDTO;
import com.deliverysl.luxurydelivery.user.exception.PasswordNotMatchException;
import com.deliverysl.luxurydelivery.user.exception.UserNotFoundException;
import com.deliverysl.luxurydelivery.user.mapper.RiderMapper;
import com.deliverysl.luxurydelivery.user.model.Rider;
import com.deliverysl.luxurydelivery.utils.BaseServiceImpl;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class RiderService extends BaseServiceImpl<Rider,Long> {

    private final RiderMapper riderMapper;
    private final PasswordEncoder passwordEncoder;
    private final RefreshTokenService sessions;

    @Transactional
    public Rider create(CreateRiderDTO createRiderDTO){

        if (!createRiderDTO.password().equals(createRiderDTO.confirmPassword())){
            throw new PasswordNotMatchException();
        }

        Rider rider = riderMapper.toEntity(createRiderDTO);
        rider.setPassword(passwordEncoder.encode(createRiderDTO.password()));
        return save(rider);

    }

    @Transactional
    public Rider edit(CreateRiderDTO createRiderDTO, Long id){

        if (!createRiderDTO.password().equals(createRiderDTO.confirmPassword())){
            throw new PasswordNotMatchException();
        }

        return findOptionalById(id).map(rider -> {
            rider.setName(createRiderDTO.name());
            rider.setSurnames(createRiderDTO.surname());
            rider.setEmail(createRiderDTO.email());
            rider.setPassword(passwordEncoder.encode(createRiderDTO.password()));
            rider.setCredentialsNonExpired(true);
            rider.setLastPasswordChangeAt(LocalDateTime.now());
            sessions.deleteByUser(rider);
            rider.setAvatar(createRiderDTO.avatar());
            rider.setDni(createRiderDTO.dni());
            rider.setLocation(createRiderDTO.location());
            return save(rider);
                }
        ).orElseThrow(() -> new UserNotFoundException(id));
    }

}
