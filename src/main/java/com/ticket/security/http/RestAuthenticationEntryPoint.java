package com.ticket.security.http;

import java.io.IOException;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import com.ticket.security.exception.SecurityErrorCode;
import com.ticket.shared.web.ApiResponse;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class RestAuthenticationEntryPoint implements AuthenticationEntryPoint {
    private final JsonMapper jsonMapper;

    @Override
    public void commence(
            final HttpServletRequest request,
            final HttpServletResponse response,
            final AuthenticationException authException)
            throws IOException, ServletException {
        // 필터가 남긴 만료·무효 안내 문구다. 토큰이 없어 막힌 요청이면 기본 문구를 싣는다.
        final Object jwtError = request.getAttribute(AccessTokenAuthenticationFilter.FAILURE_ATTRIBUTE);
        final SecurityErrorCode errorCode = SecurityErrorCode.E1000;
        // SecurityExceptionHandler와 같은 상태다 — 이 경로는 filter chain에서 나서 그 handler를
        // 거치지 않으므로 여기서 다시 정한다.
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8");

        jsonMapper.writeValue(
                response.getWriter(),
                ApiResponse.error(
                        errorCode.getCode(),
                        errorCode.getMessage(),
                        jwtError != null ? jwtError : errorCode.getMessage()));
    }
}
