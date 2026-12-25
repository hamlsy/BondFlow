package dev.bondflow.seed;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;

public record SeedData(SeedConfig config, List<LocalDate> days, List<SeedBond> bonds, List<SeedTrade> trades) {

    /** 전체 내용의 SHA-256. 같은 seed와 규모가 같은 데이터를 만들었는지 측정 기록으로 확인할 때 쓴다. */
    public String digest() {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        add(sha, config);
        days.forEach(d -> add(sha, d));
        bonds.forEach(b -> add(sha, b));
        trades.forEach(t -> add(sha, t));
        return HexFormat.of().formatHex(sha.digest());
    }

    private static void add(MessageDigest sha, Object row) {
        sha.update((row + "\n").getBytes(StandardCharsets.UTF_8));
    }
}
