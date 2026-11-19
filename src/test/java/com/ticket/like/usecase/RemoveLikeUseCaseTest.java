package com.ticket.like.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.like.domain.Like;
import com.ticket.like.domain.LikeRepository;
import com.ticket.like.domain.LikeType;

@SuppressWarnings("NonAsciiCharacters")
@ExtendWith(MockitoExtension.class)
class RemoveLikeUseCaseTest {
    @Mock
    private LikeRepository likeRepository;

    @InjectMocks
    private RemoveLikeUseCase useCase;

    @Test
    void 찜한_상태면_삭제하고_갱신된_찜수를_돌려준다() {
        Like like = new Like(1L, LikeType.SHOW, 2L);
        when(likeRepository.findByMemberIdAndLikeTypeAndTargetId(1L, LikeType.SHOW, 2L))
                .thenReturn(Optional.of(like));
        when(likeRepository.countByLikeTypeAndTargetId(LikeType.SHOW, 2L)).thenReturn(4L);

        LikeStatus output = useCase.execute(new LikeInput(1L, LikeType.SHOW, 2L));

        assertThat(output.targetId()).isEqualTo(2L);
        assertThat(output.liked()).isFalse();
        assertThat(output.likeCount()).isEqualTo(4L);
        verify(likeRepository).delete(like);
    }

    @Test
    void 찜하지_않은_상태로_불러도_예외_없이_해제_상태를_돌려준다() {
        when(likeRepository.findByMemberIdAndLikeTypeAndTargetId(1L, LikeType.SHOW, 2L))
                .thenReturn(Optional.empty());
        when(likeRepository.countByLikeTypeAndTargetId(LikeType.SHOW, 2L)).thenReturn(4L);

        LikeStatus output = useCase.execute(new LikeInput(1L, LikeType.SHOW, 2L));

        assertThat(output.liked()).isFalse();
        assertThat(output.likeCount()).isEqualTo(4L);
        verify(likeRepository, never()).delete(any());
    }
}
