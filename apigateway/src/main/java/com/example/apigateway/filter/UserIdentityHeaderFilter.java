package com.example.apigateway.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Extracts the authenticated user's email from the Keycloak JWT and forwards it
 * downstream as X-User-Email, stripping any client-spoofed header value.
 * Intentionally NOT annotated with @Component so it only runs inside Spring Security's chain.
 */
public class UserIdentityHeaderFilter extends OncePerRequestFilter {

    public static final String USER_EMAIL_HEADER = "X-User-Email";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        String userEmail = null;
        if (authentication instanceof JwtAuthenticationToken jwt) {
            userEmail = jwt.getToken().getClaimAsString("email");
        }
        filterChain.doFilter(new UserIdentityRequestWrapper(request, userEmail), response);
    }

    private static final class UserIdentityRequestWrapper extends HttpServletRequestWrapper {
        private final String userEmail;

        private UserIdentityRequestWrapper(HttpServletRequest request, String userEmail) {
            super(request);
            this.userEmail = (userEmail != null && !userEmail.isBlank()) ? userEmail : null;
        }

        @Override
        public String getHeader(String name) {
            if (USER_EMAIL_HEADER.equalsIgnoreCase(name)) {
                return userEmail;
            }
            return super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            if (USER_EMAIL_HEADER.equalsIgnoreCase(name)) {
                return userEmail != null
                        ? Collections.enumeration(Collections.singletonList(userEmail))
                        : Collections.emptyEnumeration();
            }
            return super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            Set<String> names = new LinkedHashSet<>();
            for (String headerName : Collections.list(super.getHeaderNames())) {
                if (!USER_EMAIL_HEADER.equalsIgnoreCase(headerName)) {
                    names.add(headerName);
                }
            }
            if (userEmail != null) {
                names.add(USER_EMAIL_HEADER);
            }
            return Collections.enumeration(names);
        }
    }
}
