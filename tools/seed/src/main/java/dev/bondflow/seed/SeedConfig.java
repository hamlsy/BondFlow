package dev.bondflow.seed;

/** 생성 규모. 나머지 분포 값은 L절에서 확정한 상수로 {@link SeedGenerator}에 둔다. */
public record SeedConfig(long seed, int trades, int portfolios, int bonds) {

    public SeedConfig {
        if (trades < SeedGenerator.DAYS || portfolios < 1 || bonds < 1) {
            throw new IllegalArgumentException("trades >= " + SeedGenerator.DAYS + ", portfolios >= 1, bonds >= 1");
        }
    }

    /** H9 기본값: seed 42, 포트폴리오 100, 채권 2,000. */
    public static SeedConfig of(int trades) {
        return new SeedConfig(42, trades, 100, 2_000);
    }
}
