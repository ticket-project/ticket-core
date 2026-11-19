package com.ticket.member.api;

import java.util.List;
import java.util.Optional;

/**
 * 다른 module이 회원 계정을 다룰 때 쓰는 공개 계약이다. 회원 테이블과 인증 데이터의 소유권은 member에 있고, 인증 흐름을 조립하는 {@code security}는 이 계약으로만 계정을 만진다.
 *
 * <p>회원 가입과 로그인은 소셜(OAuth2) 전용이다. 비밀번호 자격 증명은 받지 않는다.
 *
 * <p>entity·저장소·프레임워크 타입은 노출하지 않는다. 여기 오가는 값은 {@link SocialIdentity}, {@link AuthenticatedMember},
 * {@link SocialAccountSnapshot}처럼 member가 소유한 공개 값뿐이다.
 *
 * <p>검증된 이메일로 찾은 기존 회원이 같은 provider의 다른 계정 ID에 이미 연결돼 있으면 {@code MemberException}(409, E2000), 탈퇴할 회원이 없으면
 * {@code NotFoundException}(404, E404)이다.
 */
public interface MemberAccountApi {
    /** 지금도 활성 회원이면 그 신원을 돌려준다. 토큰만 유효하고 계정이 사라진 경우를 걸러내기 위해 토큰 갱신·코드 교환 흐름이 부른다. 존재하지 않거나 탈퇴한 회원이면 비어 있다. */
    Optional<AuthenticatedMember> findActiveIdentity(long memberId);

    /** 정규화된 소셜 신원으로 회원을 찾고, 없으면 만들거나 기존 계정에 연결한다. 검증된 이메일만 기존 계정 연결에 쓰고, 식별은 provider와 provider 사용자 ID로 한다. */
    AuthenticatedMember resolveSocialAccount(SocialIdentity identity);

    /**
     * 회원과 소셜 연결을 DB에서 탈퇴 처리한다. 외부 provider 연결 해제는 이 호출 밖에서, 커밋 뒤에 수행한다.
     *
     * @return 외부 연결 해제에 필요한 소셜 연결 목록. 탈퇴 처리로 값이 바뀌기 전에 모아 둔 것이다
     */
    List<SocialAccountSnapshot> withdraw(long memberId);
}
