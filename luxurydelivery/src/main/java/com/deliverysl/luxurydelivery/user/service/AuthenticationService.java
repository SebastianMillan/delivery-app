package com.deliverysl.luxurydelivery.user.service;

import com.deliverysl.luxurydelivery.security.jwt.refresh.RefreshTokenService;
import com.deliverysl.luxurydelivery.user.dto.JwtUserResponse;
import com.deliverysl.luxurydelivery.user.dto.LoginRequest;
import com.deliverysl.luxurydelivery.user.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AuthenticationService {

    private final AuthenticationManager authManager;
    private final RefreshTokenService refreshTokenService;

    public JwtUserResponse login(LoginRequest loginRequest){
        return refreshTokenService.replaceWithJwt(authenticate(loginRequest));
    }

    public User authenticate(LoginRequest loginRequest) {
        return (User) authManager.authenticate(new UsernamePasswordAuthenticationToken(
                loginRequest.username(), loginRequest.password()
        )).getPrincipal();
    }
}
