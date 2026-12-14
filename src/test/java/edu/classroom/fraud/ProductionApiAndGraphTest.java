package edu.classroom.fraud;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ProductionApiAndGraphTest {
    private static final Path WORKSPACE = testWorkspace();
    @Autowired MockMvc mvc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("copilot.data-file", WORKSPACE::toString);
    }

    @Test
    void dryRunScoreBatchIngestSimulationAndMlEndpointsWorkEndToEnd() throws Exception {
        String dryRunTx = """
                {"id":"DRY-901","accountId":"ACC-202","deviceId":"DEV-ROGUE","beneficiaryId":"BEN-ROGUE",
                 "amount":9890.00,"occurredAt":"2026-10-12T02:10:00Z","paymentStatus":"APPROVED"}
                """;
        mvc.perform(post("/api/transactions/score").contentType("application/json").content(dryRunTx))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-RateLimit-Remaining"))
                .andExpect(jsonPath("$.mlAssessment.riskScore").isNumber())
                .andExpect(jsonPath("$.mlAssessment.topAttributions", not(empty())));

        // Batch ingest two clean payments
        String batch = """
                {"transactions":[
                  {"id":"BATCH-1","accountId":"ACC-B1","deviceId":"DEV-B1","beneficiaryId":"BEN-B1",
                   "amount":450.00,"occurredAt":"2026-10-12T09:00:00Z","paymentStatus":"APPROVED"},
                  {"id":"BATCH-2","accountId":"ACC-B2","deviceId":"DEV-B2","beneficiaryId":"BEN-B2",
                   "amount":550.00,"occurredAt":"2026-10-12T09:05:00Z","paymentStatus":"APPROVED"}
                ]}
                """;
        mvc.perform(post("/api/transactions/batch").contentType("application/json").content(batch))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.created").value(2));

        // Simulate mule ring & ingest -> ML/Graph catches coordinated ring
        mvc.perform(post("/api/transactions/simulate/mule-ring").contentType("application/json")
                        .content("{\"ingest\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(4))
                .andExpect(jsonPath("$.flagged", greaterThanOrEqualTo(1)));

        // Graph, Audit Hash Chain Verification, Case Report, and CSV Export
        mvc.perform(get("/api/cases/CASE-TX-105/graph"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes", not(empty())))
                .andExpect(jsonPath("$.summary.clusterRiskLevel").isString());

        mvc.perform(get("/api/cases/CASE-TX-105/audit/verify"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.headHash", not(emptyString())));

        mvc.perform(get("/api/cases/CASE-TX-105/report"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.markdownSummary", containsString("CASE-TX-105")));

        mvc.perform(get("/api/alerts/export.csv"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andExpect(content().string(containsString("CASE-TX-105")));

        // Copilot ML explanation check
        mvc.perform(post("/api/cases/CASE-TX-105/questions").contentType("application/json")
                        .content("{\"question\":\"Explain the ML model risk score and feature attributions.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.evidenceLevel").value("SUFFICIENT"))
                .andExpect(jsonPath("$.sources[*].id", hasItem("FACT-ML-TX-105")));

        // Analytics, ML Governance, Rules, and System Health
        mvc.perform(get("/api/analytics/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riskDistribution", hasSize(5)));

        mvc.perform(get("/api/analytics/network"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes", not(empty())));

        mvc.perform(get("/api/ml/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ensembleMetrics.rocAuc", greaterThan(0.85)));

        mvc.perform(post("/api/ml/retrain"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trainingHistory", hasSize(greaterThanOrEqualTo(2))));

        mvc.perform(get("/api/rules"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.velocityAttempts").value(5));

        mvc.perform(get("/api/system/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("HEALTHY"))
                .andExpect(jsonPath("$.auditChainsValid").value(true));

        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    private static Path testWorkspace() {
        try {
            return Files.createTempDirectory("fraud-prod-test-").resolve("workspace.json");
        } catch (IOException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }
}

