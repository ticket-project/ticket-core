package com.ticket.security.oauth;

import com.ticket.member.api.SocialAccountSnapshot;

/** 회원 탈퇴 후 외부 provider의 소셜 계정 연결을 해제한다. 실패는 탈퇴를 막지 않으므로 구현이 로그로 남기고 던지지 않는다. */
public interface SocialAccountUnlinker {
    void unlink(SocialAccountSnapshot connection);
}
