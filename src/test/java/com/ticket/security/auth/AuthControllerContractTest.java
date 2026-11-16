package com.ticket.security.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockCookie;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.ticket.member.api.AuthenticatedMember;
import com.ticket.member.exception.handler.MemberExceptionHandler;
import com.ticket.security.exception.AuthException;
import com.ticket.security.exception.SecurityErrorCode;
import com.ticket.security.exception.handler.SecurityExceptionHandler;
import com.ticket.security.token.IssuedAuthTokens;
import com.ticket.shared.exception.handler.GlobalExceptionHandler;

@SuppressWarnings("NonAsciiCharacters")
class AuthControllerContractTest {
    private MockMvc mockMvc;
    private final RefreshAuthTokenUseCase refreshAuthTokenUseCase = Mockito.mock(RefreshAuthTokenUseCase.class);
    private final ExchangeOAuth2TokenUseCase exchangeOAuth2TokenUseCase =
            Mockito.mock(ExchangeOAuth2TokenUseCase.class);
    private final LogoutUseCase logoutUseCase = Mockito.mock(LogoutUseCase.class);

    @BeforeEach
    void setUp() {
        AuthController controller =
                new AuthController(refreshAuthTokenUseCase, exchangeOAuth2TokenUseCase, logoutUseCase);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(
                        new GlobalExceptionHandler(), new MemberExceptionHandler(), new SecurityExceptionHandler())
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 리프레시_API는_쿠키가_없으면_인증_오류_계약을_지킨다() throws Exception {
        mockMvc.perform(post("/api/v1/auth/refresh"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.result").value("ERROR"))
                .andExpect(jsonPath("$.error.code").value("E1000"));
    }

    @Test
    void 리프레시_API는_성공_응답과_refresh_cookie를_내린다() throws Exception {
        when(refreshAuthTokenUseCase.execute(any(RefreshAuthTokenUseCase.Input.class)))
                .thenReturn(
                        new IssuedAuthTokens("new-access-token", "new-refresh-token", "Bearer", 1800L, 1209600L, 1L));

        mockMvc.perform(post("/api/v1/auth/refresh").cookie(new MockCookie("refresh_token", "refresh-token")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("SUCCESS"))
                .andExpect(jsonPath("$.data.accessToken").value("new-access-token"))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.memberId").value(1))
                .andExpect(header().string(
                                "Set-Cookie", org.hamcrest.Matchers.containsString("refresh_token=new-refresh-token")))
                .andExpect(jsonPath("$.error").isEmpty())
                // 본문은 글자 단위로 고정한다. refresh token은 HttpOnly 쿠키로만 나가고 본문에 실리면 안 된다.
                .andExpect(jsonPath("$.data.refreshToken").doesNotExist())
                .andExpect(content()
                        .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("new-refresh-token"))))
                .andExpect(
                        content()
                                .string(
                                        "{\"data\":{\"accessToken\":\"new-access-token\",\"tokenType\":\"Bearer\",\"expiresIn\":1800,\"memberId\":1},\"error\":null,\"result\":\"SUCCESS\"}"));
    }

    @Test
    void OAuth2_token_API는_성공_응답과_refresh_cookie를_내린다() throws Exception {
        when(exchangeOAuth2TokenUseCase.execute(any(ExchangeOAuth2TokenUseCase.Input.class)))
                .thenReturn(new IssuedAuthTokens(
                        "oauth-access-token", "oauth-refresh-token", "Bearer", 1800L, 1209600L, 7L));

        mockMvc.perform(post("/api/v1/auth/oauth2/token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "code": "oauth-code"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("SUCCESS"))
                .andExpect(jsonPath("$.data.accessToken").value("oauth-access-token"))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.memberId").value(7))
                .andExpect(header().string(
                                "Set-Cookie",
                                org.hamcrest.Matchers.containsString("refresh_token=oauth-refresh-token")))
                .andExpect(jsonPath("$.error").isEmpty())
                .andExpect(jsonPath("$.data.refreshToken").doesNotExist())
                .andExpect(content()
                        .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("oauth-refresh-token"))))
                .andExpect(
                        content()
                                .string(
                                        "{\"data\":{\"accessToken\":\"oauth-access-token\",\"tokenType\":\"Bearer\",\"expiresIn\":1800,\"memberId\":7},\"error\":null,\"result\":\"SUCCESS\"}"));
    }

    @Test
    void 로그아웃_API는_성공_응답과_쿠키_삭제를_내린다() throws Exception {
        AuthenticatedMember principal = new AuthenticatedMember(1L, "MEMBER");
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, java.util.List.of()));

        mockMvc.perform(post("/api/v1/auth/logout").cookie(new MockCookie("refresh_token", "refresh-token")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("SUCCESS"))
                .andExpect(jsonPath("$.data").isEmpty())
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Max-Age=0")))
                .andExpect(jsonPath("$.error").isEmpty())
                // data는 null이 아니라 빈 객체다. FE가 보는 모양이라 글자 단위로 고정한다.
                .andExpect(content().string("{\"data\":{},\"error\":null,\"result\":\"SUCCESS\"}"));
    }

    @Test
    void 로그아웃_API는_실패해도_refresh_cookie를_삭제한다() throws Exception {
        AuthenticatedMember principal = new AuthenticatedMember(1L, "MEMBER");
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, java.util.List.of()));
        Mockito.doThrow(new AuthException(SecurityErrorCode.E1000))
                .when(logoutUseCase)
                .execute(any(LogoutUseCase.Input.class));

        mockMvc.perform(post("/api/v1/auth/logout").cookie(new MockCookie("refresh_token", "refresh-token")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.result").value("ERROR"))
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Max-Age=0")));
    }

    @Test
    void 소셜_로그인_URL_API는_현재_요청_주소_기준_진입_URL을_내린다() throws Exception {
        mockMvc.perform(get("/api/v1/auth/social/urls"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("SUCCESS"))
                .andExpect(jsonPath("$.data.google").value("http://localhost/api/v1/auth/oauth2/authorize/google"))
                .andExpect(jsonPath("$.data.kakao").value("http://localhost/api/v1/auth/oauth2/authorize/kakao"))
                .andExpect(jsonPath("$.data.length()").value(2));
    }

    @Test
    void 소셜_로그인_URL은_context_path를_한_번만_이어_붙인다() throws Exception {
        mockMvc.perform(get("/app/api/v1/auth/social/urls").contextPath("/app"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.google").value("http://localhost/app/api/v1/auth/oauth2/authorize/google"));
    }
}
