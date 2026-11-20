package com.ticket.like.domain;

import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.ticket.shared.jpa.AuditedEntity;

import lombok.Getter;

@Getter
@Entity
@Table(name = "LIKES")
public class Like extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** member module의 회원 id. 모듈을 넘는 JPA 연관관계는 금지라 id만 갖는다(ADR 0003 §4). */
    @Column(name = "member_id", nullable = false)
    private Long memberId;

    /** 찜 대상의 종류다. 지금은 {@link LikeType#SHOW} 하나뿐이다. */
    @Enumerated(EnumType.STRING)
    @Column(name = "like_type", nullable = false, length = 20)
    private LikeType likeType;

    /** 찜 대상(예: show) id. 모듈을 넘는 참조라 id만 갖는다. 대상이 있는지는 확인하지 않는다({@code AddLikeUseCase}). */
    @Column(name = "target_id", nullable = false)
    private Long targetId;

    protected Like() {}

    public Like(final Long memberId, final LikeType likeType, final Long targetId) {
        this.memberId = Objects.requireNonNull(memberId, "memberId must not be null");
        this.likeType = Objects.requireNonNull(likeType, "likeType must not be null");
        this.targetId = Objects.requireNonNull(targetId, "targetId must not be null");
    }
}
