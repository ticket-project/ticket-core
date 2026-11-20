package com.ticket.show.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.ticket.shared.jpa.AuditedEntity;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 카테고리에 속하는 세부 분류다. 예: 콘서트(카테고리) 아래 힙합, R&amp;B, K-POP(장르). */
@Getter
@Entity
@Table(name = "GENRES")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Genre extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, nullable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    /** Category id. 다른 aggregate라 id로만 참조한다. */
    @Column(name = "category_id", nullable = false)
    private Long categoryId;

    public Genre(String code, String name, Long categoryId) {
        this.code = code;
        this.name = name;
        this.categoryId = categoryId;
    }
}
