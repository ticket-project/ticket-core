package com.ticket.security.auth;

import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import com.ticket.member.api.AuthenticatedMember;
import com.ticket.security.http.RefreshTokenCookieWriter;
import com.ticket.security.oauth.OAuth2EndpointConstants;
import com.ticket.security.token.IssuedAuthTokens;
import com.ticket.shared.web.ApiResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(name = "인증(Auth)", description = "토큰 재발급, 로그아웃, 소셜 로그인 관련 API")
public class AuthController {
    private static final String TOKEN_TYPE = "Bearer";

    private final RefreshAuthTokenUseCase refreshAuthTokenUseCase;
    private final ExchangeOAuth2TokenUseCase exchangeOAuth2TokenUseCase;
    private final LogoutUseCase logoutUseCase;

    @Operation(summary = "토큰 재발급", description = """
            HttpOnly 쿠키의 Refresh Token으로 Access Token을 재발급하고,
            새로운 Refresh Token으로 쿠키를 교체합니다.
            """)
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "토큰 재발급 성공"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "401",
                description = "유효하지 않거나 만료된 Refresh Token")
    })
    @PostMapping("/refresh")
    public ApiResponse<TokenResponse> refresh(
            @Parameter(hidden = true)
                    @CookieValue(name = RefreshTokenCookieWriter.REFRESH_TOKEN_COOKIE_NAME, required = false)
                    final String refreshToken,
            @Parameter(hidden = true) final HttpServletResponse response) {
        final RefreshAuthTokenUseCase.Input input = RefreshAuthTokenUseCase.Input.from(refreshToken);
        return withRefreshCookie(refreshAuthTokenUseCase.execute(input), response);
    }

    @Operation(summary = "OAuth2 토큰 교환", description = """
            소셜 로그인 성공 후 발급된 1회용 인증 코드를 Access Token으로 교환합니다.
            Refresh Token은 HttpOnly 쿠키로 설정됩니다.
            """)
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "토큰 교환 성공"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "유효하지 않거나 만료된 인증 코드")
    })
    @PostMapping("/oauth2/token")
    public ApiResponse<TokenResponse> exchangeOAuth2Token(
            @RequestBody @Valid final ExchangeOAuth2TokenRequest request,
            @Parameter(hidden = true) final HttpServletResponse response) {
        return withRefreshCookie(exchangeOAuth2TokenUseCase.execute(request.toInput()), response);
    }

    @Operation(summary = "소셜 로그인 URL 조회", description = "Google, Kakao 소셜 로그인 진입 URL을 반환합니다.")
    @GetMapping("/social/urls")
    public ApiResponse<Map<String, String>> getSocialLoginUrls() {
        return ApiResponse.success(Map.of("google", socialLoginUrl("google"), "kakao", socialLoginUrl("kakao")));
    }

    /** 현재 요청의 scheme·host·context path 위에 OAuth2 진입 경로를 붙인다. */
    private static String socialLoginUrl(final String registrationId) {
        return ServletUriComponentsBuilder.fromCurrentContextPath()
                .path(OAuth2EndpointConstants.AUTHORIZATION_BASE_URI + "/" + registrationId)
                .toUriString();
    }

    @Operation(summary = "로그아웃", description = """
            Refresh Token을 무효화하고 쿠키를 삭제합니다.
            Access Token은 서버가 폐기하지 않아 만료될 때까지 유효합니다.
            """)
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "로그아웃 성공"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "인증 필요"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "403",
                description = "다른 회원의 Refresh Token (E1001)")
    })
    @PostMapping("/logout")
    public ApiResponse<Map<String, Object>> logout(
            @Parameter(hidden = true) @AuthenticationPrincipal final AuthenticatedMember member,
            @Parameter(hidden = true)
                    @CookieValue(name = RefreshTokenCookieWriter.REFRESH_TOKEN_COOKIE_NAME, required = false)
                    final String refreshToken,
            @Parameter(hidden = true) final HttpServletResponse response) {
        try {
            final LogoutUseCase.Input input = LogoutUseCase.Input.of(member.memberId(), refreshToken);
            logoutUseCase.execute(input);
            // data는 null이 아니라 빈 객체 {}다. FE가 보는 모양이라 그대로 둔다.
            return ApiResponse.success(Map.of());
        } finally {
            RefreshTokenCookieWriter.deleteRefreshTokenCookie(response);
        }
    }

    /** refresh token은 HttpOnly 쿠키로만 내보내고 본문에는 {@link TokenResponse}만 싣는다. */
    private static ApiResponse<TokenResponse> withRefreshCookie(
            final IssuedAuthTokens tokens, final HttpServletResponse response) {
        RefreshTokenCookieWriter.addRefreshTokenCookie(response, tokens.refreshToken(), tokens.refreshTokenExpiresIn());
        return ApiResponse.success(
                new TokenResponse(tokens.accessToken(), TOKEN_TYPE, tokens.expiresIn(), tokens.memberId()));
    }

    /**
     * 토큰 재발급·OAuth2 교환의 응답 본문이다. <b>refreshToken 필드를 두지 않는다</b> — refresh token은 HttpOnly 쿠키로만 나간다. component 순서가 JSON
     * 필드 순서다.
     */
    public record TokenResponse(String accessToken, String tokenType, long expiresIn, Long memberId) {
        @Override
        public String toString() {
            return "TokenResponse[accessToken=[REDACTED], tokenType=" + tokenType + ", expiresIn=" + expiresIn
                    + ", memberId=" + memberId + ']';
        }
    }
}
