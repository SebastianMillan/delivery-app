package com.deliverysl.luxurydelivery.security;

import com.deliverysl.luxurydelivery.security.jwt.access.JwtTokenException;
import com.deliverysl.luxurydelivery.user.controller.MeController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;

import java.io.IOException;

@Component
public class JwtAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final HandlerExceptionResolver resolver;

    public JwtAuthenticationEntryPoint(@Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public void commence(HttpServletRequest request,
                         HttpServletResponse response,
                         AuthenticationException authException) throws IOException {

        if (request.getRequestURI().equals(request.getContextPath() + MeController.PATH)) {
            resolver.resolveException(request, response, null, new JwtTokenException("Session is no longer active"));
            return;
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("""
                {
                  "error": "Unauthorized",
                  "message": "%s"
                }
                """.formatted(authException.getMessage()));
    }
}
