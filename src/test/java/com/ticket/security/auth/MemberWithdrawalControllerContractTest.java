package com.ticket.security.auth;

import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.ticket.member.api.AuthenticatedMember;
import com.ticket.member.exception.handler.MemberExceptionHandler;
import com.ticket.security.exception.handler.SecurityExceptionHandler;
import com.ticket.shared.exception.handler.GlobalExceptionHandler;

/** 탈퇴 endpoint가 member.web에서 security.auth로 옮겨진 뒤에도 URL·인증 회원 ID 전달·응답이 같은지 고정한다. */
@SuppressWarnings("NonAsciiCharacters")
class MemberWithdrawalControllerContractTest {
    private MockMvc mockMvc;
    private final WithdrawCurrentMemberUseCase withdrawCurrentMemberUseCase =
            Mockito.mock(WithdrawCurrentMemberUseCase.class);

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new MemberWithdrawalController(withdrawCurrentMemberUseCase))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(
                        new GlobalExceptionHandler(), new MemberExceptionHandler(), new SecurityExceptionHandler())
                .build();
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        new AuthenticatedMember(1L, "MEMBER"), null, java.util.List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 탈퇴_API는_기존_URL과_응답_계약을_유지한다() throws Exception {
        mockMvc.perform(delete("/api/v1/members"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("SUCCESS"))
                // data는 null이 아니라 빈 객체다. FE가 보는 모양이라 글자 단위로 고정한다.
                .andExpect(content().string("{\"data\":{},\"error\":null,\"result\":\"SUCCESS\"}"));

        verify(withdrawCurrentMemberUseCase).execute(new WithdrawCurrentMemberUseCase.Input(1L));
    }
}
