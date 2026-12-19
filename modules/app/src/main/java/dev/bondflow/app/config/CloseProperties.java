package dev.bondflow.app.config;

import java.math.BigDecimal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * bondflow.close.* 마감 설정(A4, B8, I1).
 *
 * @param postingMode         NAIVE(selectList + 건별 반영 + Step 끝 커밋) 또는 CHUNK(커서 + 청크 커밋)
 * @param requireIntakeClosed 체결 마감 시작 전 입력 마감 플래그가 CLOSED여야 하는지. H1 baseline만 false
 * @param chunkSize           CHUNK 모드 청크 크기와 커서 fetchSize
 * @param priceMaxMultiple    PRICE_OUT_OF_RANGE 상한: 단가 ≤ face_unit × 이 값
 */
@ConfigurationProperties("bondflow.close")
public record CloseProperties(PostingMode postingMode, Boolean requireIntakeClosed, Integer chunkSize,
                              BigDecimal priceMaxMultiple) {

    public enum PostingMode { NAIVE, CHUNK }

    public CloseProperties {
        postingMode = postingMode == null ? PostingMode.CHUNK : postingMode;
        requireIntakeClosed = requireIntakeClosed == null ? Boolean.TRUE : requireIntakeClosed;
        chunkSize = chunkSize == null ? 1000 : chunkSize;
        priceMaxMultiple = priceMaxMultiple == null ? BigDecimal.valueOf(2) : priceMaxMultiple;
    }
}
