package com.example.apigateway.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class UserIdentityHeaderFilterTest {

    private final UserIdentityHeaderFilter filter = new UserIdentityHeaderFilter();

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void setsUserEmailHeaderFromJwtAndOverridesSpoofedHeader() throws Exception {
        Jwt jwt = Jwt.withTokenValue("dummy-token")
                .header("alg", "none")
                .claim("sub", "user-123")
                .claim("email", "customer@example.com")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(UserIdentityHeaderFilter.USER_EMAIL_HEADER, "evil@example.com");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> headerValue = new AtomicReference<>();
        AtomicReference<List<String>> headerValues = new AtomicReference<>();
        AtomicReference<List<String>> headerNames = new AtomicReference<>();

        FilterChain chain = (req, res) -> {
            HttpServletRequest httpReq = (HttpServletRequest) req;
            headerValue.set(httpReq.getHeader(UserIdentityHeaderFilter.USER_EMAIL_HEADER));
            headerValues.set(Collections.list(httpReq.getHeaders(UserIdentityHeaderFilter.USER_EMAIL_HEADER)));
            headerNames.set(Collections.list(httpReq.getHeaderNames()));
        };

        filter.doFilter(request, response, chain);

        assertThat(headerValue.get()).isEqualTo("customer@example.com");
        assertThat(headerValues.get()).containsExactly("customer@example.com");
        assertThat(headerNames.get())
                .anyMatch(name -> UserIdentityHeaderFilter.USER_EMAIL_HEADER.equalsIgnoreCase(name));
    }

    @Test
    void stripsSpoofedHeaderWhenUnauthenticated() throws Exception {
        SecurityContextHolder.clearContext();

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(UserIdentityHeaderFilter.USER_EMAIL_HEADER, "admin@example.com");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> headerValue = new AtomicReference<>();
        AtomicReference<List<String>> headerValues = new AtomicReference<>();
        AtomicReference<List<String>> headerNames = new AtomicReference<>();

        FilterChain chain = (req, res) -> {
            HttpServletRequest httpReq = (HttpServletRequest) req;
            headerValue.set(httpReq.getHeader(UserIdentityHeaderFilter.USER_EMAIL_HEADER));
            headerValues.set(Collections.list(httpReq.getHeaders(UserIdentityHeaderFilter.USER_EMAIL_HEADER)));
            headerNames.set(Collections.list(httpReq.getHeaderNames()));
        };

        filter.doFilter(request, response, chain);

        assertThat(headerValue.get()).isNull();
        assertThat(headerValues.get()).isEmpty();
        assertThat(headerNames.get())
                .noneMatch(name -> UserIdentityHeaderFilter.USER_EMAIL_HEADER.equalsIgnoreCase(name));
    }
}
