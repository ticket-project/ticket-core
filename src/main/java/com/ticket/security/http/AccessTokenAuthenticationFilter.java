package com.ticket.security.http;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.ticket.member.api.AuthenticatedMember;
import com.ticket.security.exception.AuthException;
import com.ticket.security.jwt.JwtAccessTokenCodec;

import lombok.extern.slf4j.Slf4j;

@Slf4j
public class AccessTokenAuthenticationFilter extends OncePerRequestFilter {
    private static final String BEARER_PREFIX = "Bearer ";
    private final JwtAccessTokenCodec accessTokenReader;

    public AccessTokenAuthenticationFilter(final JwtAccessTokenCodec accessTokenReader) {
        this.accessTokenReader = Objects.requireNonNull(accessTokenReader);
    }

    @Override
    protected void doFilterInternal(
            final HttpServletRequest request, final HttpServletResponse response, final FilterChain filterChain)
            throws ServletException, IOException {
        String authorizationHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorizationHeader == null || authorizationHeader.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }

        AuthenticatedMember member = null;
        try {
            member = accessTokenReader.authenticate(extractBearerToken(authorizationHeader));
        } catch (final IllegalArgumentException exception) {
            // Bearer 형식 자체가 잘못된 경우다. 토큰 검증까지 가지 않는다.
            markFailure(request, JwtAccessTokenCodec.INVALID_MESSAGE);
        } catch (final AuthException exception) {
            markFailure(request, exception.getData());
        }

        try {
            if (member != null) {
                authenticate(member);
            }
            filterChain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void authenticate(final AuthenticatedMember member) {
        final UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                member, null, List.of(new SimpleGrantedAuthority("ROLE_" + member.role())));
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    private String extractBearerToken(final String authorizationHeader) {
        if (!authorizationHeader.startsWith(BEARER_PREFIX)) {
            throw new IllegalArgumentException("invalid bearer token");
        }
        String token = authorizationHeader.substring(BEARER_PREFIX.length()).trim();
        if (token.isBlank()) {
            throw new IllegalArgumentException("invalid bearer token");
        }
        return token;
    }

    private void markFailure(final HttpServletRequest request, final @Nullable Object reason) {
        log.warn("access token verification failed. reason={}", reason);
        request.setAttribute(AccessTokenFailure.REQUEST_ATTRIBUTE, reason);
    }
}
