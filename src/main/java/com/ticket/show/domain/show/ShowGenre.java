package com.ticket.show.domain.show;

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

/** 공연과 장르의 연결이다. 공연은 장르를 0개 이상 가진다. */
@Getter
@Entity
@Table(name = "SHOW_GENRES")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ShowGenre extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Show aggregate에 딸린 연결 entity라 전용 Repository가 없고 production 코드는 만들지 않는다(seed로 들어온다). Show·Genre는 id로만 참조한다. */
    @Column(name = "show_id", nullable = false)
    private Long showId;

    @Column(name = "genre_id", nullable = false)
    private Long genreId;

    public ShowGenre(Long showId, Long genreId) {
        this.showId = showId;
        this.genreId = genreId;
    }
}
