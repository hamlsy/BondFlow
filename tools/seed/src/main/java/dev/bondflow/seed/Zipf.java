package dev.bondflow.seed;

import java.util.Arrays;
import java.util.Random;

/** 순위 1..n을 1/순위^s에 비례해 뽑고, 순위를 섞은 번호(1..n)로 바꾼다. */
final class Zipf {

    private final double[] cumulative;
    private final int[] numberByRank;

    Zipf(int n, double s, Random random) {
        cumulative = new double[n];
        double sum = 0;
        for (int i = 0; i < n; i++) {
            // StrictMath: 플랫폼이 달라도 같은 값(재현성)
            sum += 1 / StrictMath.pow(i + 1, s);
            cumulative[i] = sum;
        }
        numberByRank = SeedGenerator.shuffledNumbers(n, random);
    }

    int next(Random random) {
        double u = random.nextDouble() * cumulative[cumulative.length - 1];
        int i = Arrays.binarySearch(cumulative, u);
        int rank = i >= 0 ? i + 1 : -i - 1;
        return numberByRank[Math.min(rank, cumulative.length - 1)];
    }
}
