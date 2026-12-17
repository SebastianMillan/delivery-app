package com.deliverysl.luxurydelivery.security.oauth2;

import com.deliverysl.luxurydelivery.user.controller.BrowserSessionController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.web.util.WebUtils;

final class BrowserAuthorizationRequests implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    static final String PREVIOUS = BrowserAuthorizationRequests.class.getName() + ".previous";
    private final HttpSessionOAuth2AuthorizationRequestRepository requests =
            new HttpSessionOAuth2AuthorizationRequestRepository();

    @Override
    public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        return requests.loadAuthorizationRequest(request);
    }

    @Override
    public void saveAuthorizationRequest(OAuth2AuthorizationRequest authorization, HttpServletRequest request,
                                         HttpServletResponse response) {
        // The Strict cookie is scoped to the session endpoints and may not travel on the provider callback.
        var cookie = WebUtils.getCookie(request, BrowserSessionController.COOKIE);
        if (authorization != null && cookie != null) {
            authorization = OAuth2AuthorizationRequest.from(authorization)
                    .attributes(attributes -> attributes.put(PREVIOUS, cookie.getValue())).build();
        }
        requests.saveAuthorizationRequest(authorization, request, response);
    }

    @Override
    public OAuth2AuthorizationRequest removeAuthorizationRequest(HttpServletRequest request, HttpServletResponse response) {
        var authorization = requests.removeAuthorizationRequest(request, response);
        if (authorization != null) {
            request.setAttribute(PREVIOUS, authorization.getAttribute(PREVIOUS));
        }
        return authorization;
    }
}
