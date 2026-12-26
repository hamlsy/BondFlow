import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 거래가 몰린 날(2026-01-15) 마감을 반복 측정한다. 사용법은 docs/experiments/README.md.
 *
 * <pre>
 * java tools/measure/Baseline.java --out docs/experiments/raw/baseline.csv --commit HASH [--mode NAIVE]
 * </pre>
 *
 * 앞선 영업일을 모두 마감한 뒤, 몰린 날의 체결 마감과 결제 마감을 각각 1회 버리고 5회 잰다. 회차 사이에는 롤백 API로 되돌린다.
 * 회차마다 상태 해시가 같고, 보류가 없고, 대사가 통과해야 한다. 하나라도 어긋나면 멈춘다.
 */
public class Baseline {

    static final LocalDate PEAK = LocalDate.of(2026, 1, 15);
    static final LocalDate FIRST = LocalDate.of(2026, 1, 2);
    static final Duration RUN_TIMEOUT = Duration.ofHours(3);

    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    static String base = "http://localhost:8080";
    static long pollMillis = 1_000;

    record Run(long id, String status, OffsetDateTime started, OffsetDateTime ended, long processed, int held,
               String hash, String logicVersion) {
        double seconds() {
            return Duration.between(started, ended).toMillis() / 1000.0;
        }
    }

    /** GC 로그에서 읽은 구간 값. 로그가 없거나 구간에 GC가 없으면 null이고 NOT_MEASURED로 적는다. */
    record Gc(Long maxHeapMb, Double pauseMs, Double maxPauseMs) {
    }

    public static void main(String[] args) throws Exception {
        Path out = null;
        String commit = null;
        String mode = "NAIVE";
        Path gcLog = Path.of("build/measure/gc.log");
        int repeats = 5;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--out" -> out = Path.of(args[++i]);
                case "--commit" -> commit = args[++i];
                case "--mode" -> mode = args[++i];
                case "--gc-log" -> gcLog = Path.of(args[++i]);
                case "--base-url" -> base = args[++i];
                case "--repeats" -> repeats = Integer.parseInt(args[++i]);
                case "--poll-ms" -> pollMillis = Long.parseLong(args[++i]);
                default -> throw new IllegalArgumentException("unknown argument: " + args[i]);
            }
        }
        if (out == null || commit == null) {
            throw new IllegalArgumentException("--out and --commit are required");
        }
        if (Files.exists(out)) {
            throw new IllegalStateException(out + " already exists; measurements are never overwritten");
        }

        closePreviousDays();
        ensureIntakeClosed(PEAK);

        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        Files.writeString(out, "commit,mode,biz_date,basis,iteration,counted,close_run_id,started_at,ended_at,"
                + "elapsed_s,trades,trades_per_s,max_heap_mb,gc_pause_total_ms,gc_pause_max_ms,state_hash\n");
        for (String basis : List.of("EXECUTION", "SETTLEMENT")) {
            measure(basis, repeats, commit, mode, gcLog, out);
        }
        System.out.println("raw results: " + out);
    }

    /** 몰린 날보다 앞선 영업일을 마감한다. 이미 끝난 날은 건너뛰어 중단 뒤에도 이어서 할 수 있다. */
    static void closePreviousDays() throws Exception {
        for (LocalDate d = FIRST; d.isBefore(PEAK); d = d.plusDays(1)) {
            String day = get("/api/business-days/" + d);
            if (!"true".equals(field(day, "businessDay"))) {
                continue;
            }
            if (!"COMPLETED".equals(field(day, "executionCloseStatus"))) {
                ensureIntakeClosed(d);
                System.out.printf("prepare %s EXECUTION %.1fs%n", d, close(d, "EXECUTION").seconds());
            }
            if (!"COMPLETED".equals(field(day, "settlementCloseStatus"))) {
                System.out.printf("prepare %s SETTLEMENT %.1fs%n", d, close(d, "SETTLEMENT").seconds());
            }
        }
    }

    static void ensureIntakeClosed(LocalDate d) throws Exception {
        if ("OPEN".equals(field(get("/api/business-days/" + d), "intakeStatus"))) {
            post("/api/business-days/" + d + "/intake:close", "{\"reason\":\"baseline measurement\"}");
        }
    }

    static void measure(String basis, int repeats, String commit, String mode, Path gcLog, Path out)
            throws Exception {
        List<Double> seconds = new ArrayList<>();
        List<Double> rates = new ArrayList<>();
        Long maxHeap = null;
        String expectedHash = null;
        for (int i = 0; i <= repeats; i++) {
            Run run = close(PEAK, basis);
            if (!run.logicVersion().endsWith("/" + mode)) {
                throw new IllegalStateException("app runs " + run.logicVersion() + ", expected mode " + mode);
            }
            if (expectedHash != null && !expectedHash.equals(run.hash())) {
                throw new IllegalStateException("state hash differs between iterations: " + run.hash());
            }
            expectedHash = run.hash();
            String reconciliation = get("/api/reconciliation?bizDate=" + PEAK + "&basis=" + basis);
            if (!"true".equals(field(reconciliation, "passed"))) {
                throw new IllegalStateException("reconciliation failed for run " + run.id());
            }
            boolean counted = i > 0;
            double rate = run.processed() / run.seconds();
            Gc gc = gc(gcLog, run);
            if (counted) {
                seconds.add(run.seconds());
                rates.add(rate);
                maxHeap = gc.maxHeapMb() == null ? maxHeap
                        : Long.valueOf(Math.max(gc.maxHeapMb(), maxHeap == null ? 0 : maxHeap));
            }
            Files.writeString(out, String.join(",", commit, mode, PEAK.toString(), basis, String.valueOf(i),
                    String.valueOf(counted), String.valueOf(run.id()), run.started().toString(), run.ended().toString(),
                    "%.3f".formatted(run.seconds()), String.valueOf(run.processed()), "%.1f".formatted(rate),
                    value(gc.maxHeapMb()), value(gc.pauseMs()), value(gc.maxPauseMs()), run.hash()) + "\n",
                    StandardOpenOption.APPEND);
            System.out.printf("%s #%d%s %.1fs %d trades%n", basis, i, counted ? "" : " (discarded)", run.seconds(),
                    run.processed());
            if (i < repeats) {
                post("/api/close-runs/" + run.id() + "/rollback", "{\"reason\":\"baseline measurement\"}");
            }
        }
        System.out.printf("%s median %.3fs, max %.3fs, median %.1f trades/s, max heap %s MB%n", basis,
                median(seconds), seconds.stream().mapToDouble(d -> d).max().orElseThrow(), median(rates),
                value(maxHeap));
    }

    static Run close(LocalDate d, String basis) throws Exception {
        String started = post("/api/close-runs", "{\"bizDate\":\"" + d + "\",\"basis\":\"" + basis
                + "\",\"scope\":\"FULL\"}");
        long id = Long.parseLong(field(started, "closeRunId"));
        long deadline = System.nanoTime() + RUN_TIMEOUT.toNanos();
        while (true) {
            Run run = parse(get("/api/close-runs/" + id));
            if (!run.status().equals("RUNNING") && !run.status().equals("REQUESTED")) {
                if (!run.status().equals("COMPLETED") || run.held() != 0) {
                    throw new IllegalStateException("close run " + id + " ended " + run.status() + ", held "
                            + run.held());
                }
                return run;
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("close run " + id + " still running after " + RUN_TIMEOUT);
            }
            Thread.sleep(pollMillis);
        }
    }

    static Run parse(String json) {
        String ended = field(json, "endedAt");
        return new Run(Long.parseLong(field(json, "closeRunId")), field(json, "status"),
                OffsetDateTime.parse(field(json, "startedAt")), ended == null ? null : OffsetDateTime.parse(ended),
                Long.parseLong(field(json, "processedCount")), Integer.parseInt(field(json, "heldPortfolioCount")),
                field(json, "stateHash"), field(json, "logicVersion"));
    }

    private static final Pattern PAUSE = Pattern.compile(
            "^\\[([^\\]]+)\\].*Pause .* (\\d+)M->\\d+M\\(\\d+M\\) ([0-9.]+)ms$");
    private static final DateTimeFormatter GC_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ");

    /** 최대 힙은 마감 구간 안 GC 직전 사용량의 최댓값이다(GC 사이의 순간값은 알 수 없다). */
    static Gc gc(Path log, Run run) throws IOException {
        if (!Files.exists(log)) {
            return new Gc(null, null, null);
        }
        Long heap = null;
        double total = 0;
        double max = 0;
        for (String line : Files.readAllLines(log)) {
            Matcher m = PAUSE.matcher(line);
            if (!m.find()) {
                continue;
            }
            OffsetDateTime at = OffsetDateTime.parse(m.group(1), GC_TIME);
            if (at.isBefore(run.started()) || at.isAfter(run.ended())) {
                continue;
            }
            double pause = Double.parseDouble(m.group(3));
            heap = Math.max(heap == null ? 0 : heap, Long.parseLong(m.group(2)));
            total += pause;
            max = Math.max(max, pause);
        }
        return heap == null ? new Gc(null, null, null) : new Gc(heap, total, max);
    }

    static double median(List<Double> values) {
        List<Double> sorted = values.stream().sorted().toList();
        int n = sorted.size();
        return n % 2 == 1 ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2;
    }

    static String value(Object v) {
        return v == null ? "NOT_MEASURED" : v instanceof Double d ? "%.1f".formatted(d) : v.toString();
    }

    static String get(String path) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(base + path)).GET());
    }

    static String post(String path, String body) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    static String send(HttpRequest.Builder request) throws Exception {
        HttpResponse<String> response = HTTP.send(request.timeout(Duration.ofMinutes(60)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException(response.uri() + " -> " + response.statusCode() + " " + response.body());
        }
        return response.body();
    }

    /** 응답이 평평한 JSON이라 최상위 필드만 정규식으로 읽는다(라이브러리 없이). null이면 null. */
    static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*(?:\"([^\"]*)\"|(null|[^,}\\]\\s]+))").matcher(json);
        if (!m.find()) {
            throw new IllegalStateException("no field " + name + " in " + json);
        }
        return m.group(1) != null ? m.group(1) : "null".equals(m.group(2)) ? null : m.group(2);
    }
}
