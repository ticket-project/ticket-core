package com.ticket.member.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.ticket.member.api.AuthenticatedMember;
import com.ticket.member.api.MemberAccountApi;
import com.ticket.member.api.SocialAccountSnapshot;
import com.ticket.member.api.SocialIdentity;
import com.ticket.member.domain.Member;
import com.ticket.member.domain.MemberRepository;
import com.ticket.member.domain.MemberSocialAccount;
import com.ticket.member.domain.Role;
import com.ticket.member.exception.MemberErrorCode;
import com.ticket.member.exception.MemberException;
import com.ticket.member.exception.MemberNotFoundException;

import lombok.RequiredArgsConstructor;

/**
 * 회원 활성 확인·소셜 연결·탈퇴를 처리한다. 트랜잭션 경계는 공개 메서드마다 붙인다.
 *
 * <p>소셜 계정은 회원 aggregate의 자식이므로 별도 Repository를 거치지 않는다. 소셜 ID로 회원을 찾는 조회만 {@link MemberRepository}가 맡고, 연결 여부 확인과 연결
 * 추가는 {@code Member}가 자기 컬렉션으로 처리한다. provider가 검증한 이메일만 기존 계정 자동 연결과 회원 이메일에 사용한다.
 */
@Service
@RequiredArgsConstructor
public class MemberAccountService implements MemberAccountApi {
    private final MemberRepository memberRepository;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public Optional<AuthenticatedMember> findActiveIdentity(final long memberId) {
        return memberRepository.findByIdAndDeletedAtIsNull(memberId).map(this::identityOf);
    }

    @Override
    @Transactional
    public AuthenticatedMember resolveSocialAccount(final SocialIdentity identity) {
        return identityOf(getOrCreateMember(identity));
    }

    /** 회원과 소셜 연결을 함께 탈퇴 처리한다. */
    @Override
    @Transactional
    public List<SocialAccountSnapshot> withdraw(final long memberId) {
        final LocalDateTime now = LocalDateTime.now(clock);
        final Member member = findActive(memberId);
        final List<SocialAccountSnapshot> socialAccounts = member.activeSocialAccounts().stream()
                .map(account -> new SocialAccountSnapshot(account.getSocialProvider(), account.getSocialId()))
                .toList();

        member.withdraw(now);

        return socialAccounts;
    }

    /**
     * 소셜 신원으로 회원을 찾거나 만든다. 판정 순서가 곧 정책이다.
     *
     * <ol>
     *   <li>이미 이 provider 계정으로 연결된 회원이 있으면 그 회원이다 — 이메일은 보지 않는다.
     *   <li>없으면 이메일로 기존 회원을 찾는다. <b>provider가 검증한 이메일만</b> 쓰고, 검증되지 않았으면 provider ID 기반 대체 주소로 격리해 남의 계정에 붙지 않게 한다.
     *   <li>같은 이메일의 회원이 없으면 새로 만들어 연결한다.
     *   <li>있는데 이 provider 연결이 없으면 그 회원에 연결을 더한다.
     *   <li>있고 이 provider에 이미 다른 계정 ID가 연결돼 있으면 충돌이다.
     * </ol>
     */
    Member getOrCreateMember(final SocialIdentity identity) {
        final Optional<Member> linkedMember =
                memberRepository.findActiveBySocialAccount(identity.provider(), identity.providerId());
        if (linkedMember.isPresent()) {
            return linkedMember.get();
        }

        final String email = resolveEmail(identity);
        final Optional<Member> memberWithSameEmail = memberRepository.findByEmailAndDeletedAtIsNull(email);
        if (memberWithSameEmail.isEmpty()) {
            final Member member = Member.createSocialMember(email, resolveName(identity), Role.MEMBER);
            member.addSocialAccount(identity.provider(), identity.providerId());
            return memberRepository.save(member);
        }

        final Member existingMember = memberWithSameEmail.get();
        final Optional<MemberSocialAccount> linkedAccount = existingMember.findActiveSocialAccount(identity.provider());
        if (linkedAccount.isEmpty()) {
            existingMember.addSocialAccount(identity.provider(), identity.providerId());
            return memberRepository.save(existingMember);
        }
        if (!linkedAccount.get().isSameSocialId(identity.providerId())) {
            throw new MemberException(MemberErrorCode.E2000, "Email is already linked to another social account.");
        }
        return existingMember;
    }

    private String resolveEmail(final SocialIdentity identity) {
        final String email = identity.email();
        if (identity.isEmailVerified() && StringUtils.hasText(email)) {
            // StringUtils.hasText가 null과 공백을 모두 걸러 낸 뒤이므로 여기서 email은 null일 수 없다.
            return Objects.requireNonNull(email).trim().toLowerCase();
        }
        return identity.provider().name().toLowerCase() + "_" + identity.providerId() + "@social.ticket";
    }

    private String resolveName(final SocialIdentity identity) {
        final String name = identity.name();
        if (StringUtils.hasText(name)) {
            // StringUtils.hasText가 null과 공백을 모두 걸러 낸 뒤이므로 여기서 name은 null일 수 없다.
            return Objects.requireNonNull(name).trim();
        }
        return identity.provider().name().toLowerCase() + "_" + identity.providerId();
    }

    /** 인증된 본인 조회라 {@code error.data}에 id를 싣지 않는다({@link MemberNotFoundException} 참고). */
    private Member findActive(final long memberId) {
        return memberRepository.findByIdAndDeletedAtIsNull(memberId).orElseThrow(MemberNotFoundException::new);
    }

    private AuthenticatedMember identityOf(final Member member) {
        return new AuthenticatedMember(member.getId(), member.getRole().name());
    }
}
