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
class InvestigationApiTest {
    private static final Path WORKSPACE = testWorkspace();
    @Autowired MockMvc mvc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("copilot.data-file", WORKSPACE::toString);
    }

    @Test
    void fullWorkflowFromAlertThroughHumanReview() throws Exception {
        String transaction = """
                {"id":"API-501","accountId":"ACC-404","deviceId":"DEV-404","beneficiaryId":"SUPPLIER-404",
                 "amount":5500.00,"occurredAt":"2026-10-12T14:00:00Z","paymentStatus":"APPROVED"}
                """;
        mvc.perform(post("/api/transactions").contentType("application/json").content(transaction))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.caseId").value("CASE-API-501"));
        mvc.perform(post("/api/transactions").contentType("application/json").content(transaction))
                .andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(true));
        mvc.perform(post("/api/transactions").contentType("application/json").content(transaction.replace("5500.00", "5501.00")))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/alerts").param("rule", "REPEAT_PAYMENT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].caseId", hasItem("CASE-API-501")));
        mvc.perform(get("/api/cases/CASE-API-501"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.investigation.status").value("OPEN"))
                .andExpect(jsonPath("$.activity", hasSize(2)));
        mvc.perform(post("/api/cases/CASE-API-501/questions").contentType("application/json")
                        .content("{\"question\":\"Why was this payment flagged?\"}"))
                .andExpect(status().isOk()).andExpect(header().exists("X-Request-ID"))
                .andExpect(jsonPath("$.evidenceLevel").value("SUFFICIENT"))
                .andExpect(jsonPath("$.findings[0].sourceIds[0]").value("FACT-ALT-API-501-REPEAT_PAYMENT"));
        mvc.perform(post("/api/cases/CASE-API-501/notes").contentType("application/json")
                        .content("{\"author\":\"Student\",\"text\":\"Check two invoices.\"}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/cases/CASE-API-501/review").contentType("application/json")
                        .content("{\"analyst\":\"Student\",\"outcome\":\"CLOSED\",\"reason\":\"Invoices checked.\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("CLOSED"));
        mvc.perform(get("/api/cases/CASE-API-501/audit"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].type", hasItem("REVIEW_RECORDED")))
                .andExpect(jsonPath("$", hasSize(4)));
    }

    @Test
    void inputValidationAndOriginBoundaryReturnReadableErrors() throws Exception {
        mvc.perform(post("/api/cases/CASE-TX-105/questions").contentType("application/json").content("{\"question\":\" \"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0]", startsWith("question")));
        mvc.perform(post("/api/cases/CASE-TX-105/questions").contentType("application/json")
                        .header("Origin", "https://example.org").content("{\"question\":\"velocity\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.requestId", not(emptyString())));
        mvc.perform(get("/api/cases/CASE-NONE"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("Case was not found."));
    }

    private static Path testWorkspace() {
        try {
            return Files.createTempDirectory("fraud-api-test-").resolve("workspace.json");
        } catch (IOException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }
}
