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

/**
 * Bearer access token으로 인증 주체를 채운다. 보안 filter chain({@link ApiSecurityConfig}) 안에서만 쓰며, 요청이 끝나면
 * {@code SecurityContextHolderFilter}가 context를 비운다.
 *
 * <p>토큰이 잘못돼도 요청을 끊지 않는다 — 사유만 {@link #FAILURE_ATTRIBUTE}에 남기고 chain을 계속 태운다. 접근을 막을지는 URL별 접근 정책이 정하고(공개
 * API는 토큰이 무효해도 그대로 통과한다), 막기로 한 경우에만 {@link RestAuthenticationEntryPoint}가 이 문구를 401 응답의 {@code error.data}에 싣는다.
 */
@Slf4j
public class AccessTokenAuthenticationFilter extends OncePerRequestFilter {
    /** 토큰 실패 안내 문구의 request attribute 이름이다. 값이 바뀌면 entry point가 문구를 못 찾아 기본 문구로 떨어진다. */
    static final String FAILURE_ATTRIBUTE = "jwt.error";

    private static final String BEARER_PREFIX = "Bearer ";
    private final JwtAccessTokenCodec accessTokenReader;

    public AccessTokenAuthenticationFilter(final JwtAccessTokenCodec accessTokenReader) {
        this.accessTokenReader = Objects.requireNonNull(accessTokenReader);
    }

    @Override
    protected void doFilterInternal(
            final HttpServletRequest request, final HttpServletResponse response, final FilterChain filterChain)
            throws ServletException, IOException {
        final String authorizationHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorizationHeader != null && !authorizationHeader.isBlank()) {
            final String token = authorizationHeader.startsWith(BEARER_PREFIX)
                    ? authorizationHeader.substring(BEARER_PREFIX.length()).trim()
                    : "";
            if (token.isBlank()) {
                // Bearer 형식 자체가 잘못된 경우다. 토큰 검증까지 가지 않는다.
                markFailure(request, JwtAccessTokenCodec.INVALID_MESSAGE);
            } else {
                try {
                    authenticate(accessTokenReader.authenticate(token));
                } catch (final AuthException exception) {
                    markFailure(request, exception.getData());
                }
            }
        }
        filterChain.doFilter(request, response);
    }

    private void authenticate(final AuthenticatedMember member) {
        final UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                member, null, List.of(new SimpleGrantedAuthority("ROLE_" + member.role())));
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    private void markFailure(final HttpServletRequest request, final @Nullable Object reason) {
        log.warn("access token verification failed. reason={}", reason);
        request.setAttribute(FAILURE_ATTRIBUTE, reason);
    }
}
