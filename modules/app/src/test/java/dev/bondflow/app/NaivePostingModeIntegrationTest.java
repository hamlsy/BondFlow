package dev.bondflow.app;

import org.junit.jupiter.api.DisplayName;
import org.springframework.test.context.TestPropertySource;

/** INV-08: NAIVE 모드(A4 baseline: 전부 읽고 건별 갱신). 시나리오는 {@link PostingModeScenarioTestBase}. */
@DisplayName("INV-08 반영 모드 NAIVE")
@TestPropertySource(properties = "bondflow.close.posting-mode=NAIVE")
class NaivePostingModeIntegrationTest extends PostingModeScenarioTestBase {
}
