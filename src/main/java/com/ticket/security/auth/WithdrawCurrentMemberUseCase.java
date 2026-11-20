package com.ticket.security.auth;

import static com.ticket.shared.api.InputChecks.requirePositiveId;

import org.springframework.stereotype.Service;

import com.ticket.member.api.MemberAccountApi;
import com.ticket.security.oauth.SocialAccountUnlinker;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class WithdrawCurrentMemberUseCase {
    private final MemberAccountApi memberAccountApi;
    private final SocialAccountUnlinker socialAccountUnlinker;

    public record Input(Long memberId) {
        public Input {
            requirePositiveId(memberId, "memberId");
        }
    }

    /** 연결 해제 실패 처리는 {@link SocialAccountUnlinker}를 따른다. */
    public void execute(final Input input) {
        memberAccountApi.withdraw(input.memberId()).forEach(socialAccountUnlinker::unlink);
    }
}
