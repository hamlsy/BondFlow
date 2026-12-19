package dev.bondflow.app;

import org.junit.jupiter.api.DisplayName;
import org.springframework.test.context.TestPropertySource;

/** INV-08: CHUNK 모드(기본값을 명시). 시나리오는 {@link PostingModeScenarioTestBase}. */
@DisplayName("INV-08 반영 모드 CHUNK")
@TestPropertySource(properties = "bondflow.close.posting-mode=CHUNK")
class ChunkPostingModeIntegrationTest extends PostingModeScenarioTestBase {
}
