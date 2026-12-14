package edu.classroom.fraud;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import edu.classroom.fraud.ml.MlModels.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class Models {
    private Models() {}

    public enum PaymentStatus { APPROVED, DECLINED }
    public enum CaseStatus { OPEN, NEEDS_MORE_INFORMATION, ESCALATED, CLOSED }
    public enum EvidenceLevel { SUFFICIENT, LIMITED, INSUFFICIENT }
    public enum SourceType { CASE_FACT, RULE, RUNBOOK, HISTORY, NOTE }
    public enum EventType { ALERT_CREATED, QUESTION_ANSWERED, NOTE_ADDED, REVIEW_RECORDED, MODEL_RETRAINED, CONFIG_UPDATED }

    public enum Rule {
        VELOCITY("Rapid payment attempts"),
        NEW_DEVICE_BENEFICIARY("New device and beneficiary"),
        LARGE_TRANSFER("Unusually large transfer"),
        REPEAT_PAYMENT("Possible repeat payment"),
        ML_ANOMALY("ML ensemble risk anomaly");

        private final String label;
        Rule(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    public record Transaction(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,40}") String id,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,40}") String accountId,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,40}") String deviceId,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,40}") String beneficiaryId,
            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
            @NotNull Instant occurredAt,
            @NotNull PaymentStatus paymentStatus) {}

    public record Trigger(Rule rule, String fact, List<String> transactionIds) {}
    public record FraudAlert(String id, String transactionId, Instant createdAt, List<Trigger> triggers) {}
    public record InvestigationCase(String id, FraudAlert alert, CaseStatus status,
                                    List<CaseNote> notes, List<ReviewDecision> reviews) {}
    public record CaseNote(String id, String author, String text, Instant recordedAt) {}
    public record ReviewDecision(CaseStatus outcome, String analyst, String reason, Instant recordedAt) {}
    public record KnowledgeDocument(String id, String title, SourceType type, String text,
                                    List<String> keywords, List<String> recommendedChecks) {}
    public record Source(String id, String title, SourceType type, String excerpt) {}
    public record Finding(String text, List<String> sourceIds) {}
    public record CopilotAnswer(String requestId, EvidenceLevel evidenceLevel, String summary,
                                List<Finding> findings, List<String> recommendedChecks,
                                List<String> missingInformation, List<Source> sources,
                                List<Source> retrievedSources, long retrievalMicros, long generationMicros) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AuditEvent(String caseId, EventType type, Instant recordedAt, String actor,
                             String detail, String requestId, List<String> citedSourceIds,
                             Long retrievalMicros, Long generationMicros,
                             String eventHash, String previousHash) {
        public AuditEvent(String caseId, EventType type, Instant recordedAt, String actor,
                          String detail, String requestId, List<String> citedSourceIds,
                          Long retrievalMicros, Long generationMicros) {
            this(caseId, type, recordedAt, actor, detail, requestId, citedSourceIds, retrievalMicros, generationMicros, null, null);
        }
    }

    public record GraphNode(String id, String label, String type, int degree, boolean flagged, boolean focal) {}
    public record GraphEdge(String source, String target, String relation, int txCount, BigDecimal totalAmount, boolean anomalous) {}
    public record NetworkSummary(int sharedDeviceAccounts, int beneficiaryFanInAccounts, int accountDeviceCount,
                                 int totalConnectedNodes, String clusterRiskLevel, List<String> connectedCaseIds) {}
    public record GraphView(List<GraphNode> nodes, List<GraphEdge> edges, NetworkSummary summary) {}

    public record CaseView(InvestigationCase investigation, Transaction payment, List<Transaction> activity,
                           MlAssessment mlAssessment, NetworkSummary graphSummary) {
        public CaseView(InvestigationCase investigation, Transaction payment, List<Transaction> activity) {
            this(investigation, payment, activity, null, null);
        }
    }

    public record AlertRow(String caseId, CaseStatus status, FraudAlert alert, Transaction payment,
                           MlAssessment mlAssessment) {
        public AlertRow(String caseId, CaseStatus status, FraudAlert alert, Transaction payment) {
            this(caseId, status, alert, payment, null);
        }
    }

    public record Submission(Transaction payment, String caseId, boolean duplicate, MlAssessment mlAssessment,
                             List<Trigger> triggers) {
        public Submission(Transaction payment, String caseId, boolean duplicate) {
            this(payment, caseId, duplicate, null, List.of());
        }
    }

    public record ScoredTransaction(Transaction payment, String caseId, CaseStatus caseStatus,
                                    MlAssessment mlAssessment, List<Trigger> triggers) {}

    public record BatchTransactionRequest(@NotEmpty @Size(max = 100) List<@Valid Transaction> transactions) {}
    public record BatchSubmissionResult(int total, int created, int duplicates, int flagged,
                                        List<Submission> results, List<String> errors) {}
    public record SimulationRequest(boolean ingest) {}
    public record SimulationResponse(String scenario, String description, int count, int flagged,
                                     List<Submission> results) {}

    public record AuditVerification(String caseId, boolean valid, int chainLength, String headHash,
                                    Instant verifiedAt, String message) {}

    public record CaseReport(String caseId, Instant generatedAt, CaseStatus status, Transaction payment,
                             MlAssessment mlAssessment, NetworkSummary graphSummary, List<Trigger> triggers,
                             List<CaseNote> notes, List<ReviewDecision> reviews, AuditVerification auditIntegrity,
                             String markdownSummary) {}

    public record RuleConfigUpdate(
            @Min(2) Integer velocityAttempts,
            @Min(1) Integer velocityMinutes,
            @Min(1) Integer historyDays,
            @Min(1) Integer largeMinHistory,
            @DecimalMin("0.01") BigDecimal largeMinAmount,
            @DecimalMin(value = "1", inclusive = false) BigDecimal largeMultiplier,
            @Min(1) Integer repeatHours
    ) {}

    public record RiskBucket(String label, int minScore, int maxScore, int count) {}
    public record RuleBreakdown(String rule, String label, int count, int openCount, double avgRiskScore) {}
    public record HourlyPoint(String hourBucket, int totalTransactions, int flaggedCount, double avgRiskScore) {}
    public record AnalyticsOverview(
            int totalTransactions,
            int totalCases,
            int openCases,
            int escalatedCases,
            int closedCases,
            int mlOnlyDetections,
            double totalVolumeInr,
            double flaggedVolumeInr,
            double meanRiskScore,
            int highRiskDevices,
            int highRiskBeneficiaries,
            List<RiskBucket> riskDistribution,
            List<RuleBreakdown> ruleBreakdown,
            List<HourlyPoint> hourlyTrend
    ) {}

    public record SystemHealth(
            String status,
            Instant timestamp,
            long uptimeSeconds,
            String workspacePath,
            long workspaceSizeBytes,
            int totalPayments,
            int totalCases,
            int totalAuditEvents,
            boolean auditChainsValid,
            String mlModelVersion,
            double mlRocAuc,
            long scoredRequests,
            double p50LatencyMs,
            double p95LatencyMs,
            long heapUsedMb,
            long heapMaxMb,
            boolean apiKeyEnabled
    ) {}

    public record Question(@NotBlank @Size(max = 500) String question) {}
    public record NoteInput(@NotBlank @Size(max = 60) String author, @NotBlank @Size(max = 1500) String text) {}
    public record ReviewInput(@NotNull CaseStatus outcome, @NotBlank @Size(max = 60) String analyst,
                              @NotBlank @Size(max = 1500) String reason) {}
}
