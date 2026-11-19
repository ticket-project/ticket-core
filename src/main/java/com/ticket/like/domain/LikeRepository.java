package com.ticket.like.domain;

import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.repository.Repository;

/**
 * 찜 aggregate의 저장과 복원을 담당하는 도메인 Repository다. 구현은 Spring Data JPA가 만든다.
 *
 * <p>{@link #like(Long, LikeType, Long)}은 scalar id만 받는다 — member·대상 모두 이 module 밖의 값이라(모듈을 넘나드는 JPA 연관관계 금지, ADR 0003
 * §4) {@code EntityManager.getReference}로 FK 전용 참조를 만들 필요 없이 값 그대로 entity를 구성한다.
 */
public interface LikeRepository extends Repository<Like, Long> {
    default Like like(final Long memberId, final LikeType likeType, final Long targetId) {
        return save(new Like(memberId, likeType, targetId));
    }

    <S extends Like> S save(S like);

    void delete(Like like);

    boolean existsByMemberIdAndLikeTypeAndTargetId(Long memberId, LikeType likeType, Long targetId);

    Optional<Like> findByMemberIdAndLikeTypeAndTargetId(Long memberId, LikeType likeType, Long targetId);

    long countByLikeTypeAndTargetId(LikeType likeType, Long targetId);

    /** 찜 id 내림차순 커서 페이지다. 첫 페이지는 {@code id < Long.MAX_VALUE}로 부른다. */
    Slice<Like> findByMemberIdAndLikeTypeAndIdLessThanOrderByIdDesc(
            Long memberId, LikeType likeType, Long id, Pageable pageable);
}
