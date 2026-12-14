package edu.classroom.fraud;

import edu.classroom.fraud.ml.FraudMlEngine;
import edu.classroom.fraud.ml.MlModels.*;
import edu.classroom.fraud.ml.MlSettings;
import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import static edu.classroom.fraud.JsonWorkspace.*;
import static edu.classroom.fraud.Models.*;

@Service
public class InvestigationService {
    private static final DateTimeFormatter HOUR_FMT = DateTimeFormatter.ofPattern("MM-dd HH:00").withZone(ZoneOffset.UTC);

    private final JsonWorkspace workspace;
    private final RuleEngine rules;
    private final CopilotService copilot;
    private final FraudMlEngine mlEngine;
    private final GraphRiskAnalyzer graphAnalyzer;
    private final RequestBoundary boundary;

    private final AtomicReference<RuleSettings> activeRules;
    private final Instant startedAt = Instant.now();
    private final AtomicLong scoredRequests = new AtomicLong(0);
    private final double[] latencyRing = new double[256];
    private int latencyCursor = 0;
    private int latencyCount = 0;

    public InvestigationService(JsonWorkspace workspace, RuleEngine rules, CopilotService copilot) {
        this(workspace, rules, copilot, new FraudMlEngine(), new GraphRiskAnalyzer(), null);
    }

    @Autowired
    public InvestigationService(JsonWorkspace workspace, RuleEngine rules, CopilotService copilot,
                                FraudMlEngine mlEngine, GraphRiskAnalyzer graphAnalyzer, RequestBoundary boundary) {
        this.workspace = workspace;
        this.rules = rules;
        this.copilot = copilot;
        this.mlEngine = mlEngine;
        this.graphAnalyzer = graphAnalyzer;
        this.boundary = boundary;

        Snapshot initial = workspace.read();
        this.activeRules = new AtomicReference<>(initial.customRules() != null ? initial.customRules() : rules.settings());
        if (initial.customMl() != null) {
            MlSettings cm = initial.customMl();
            mlEngine.updateConfig(new MlConfigUpdate(cm.reviewThreshold(), cm.escalationThreshold(),
                    cm.autoFlagHighRisk(), cm.lrWeight(), cm.gbdtWeight(), cm.iforestWeight()));
        }
    }

    public Submission submit(Transaction payment, String requestId) {
        validateTimestamp(payment);
        long t0 = System.nanoTime();
        var result = new AtomicReference<Submission>();
        workspace.update(data -> {
            var existing = data.payments().stream().filter(p -> p.id().equals(payment.id())).findFirst();
            if (existing.isPresent()) {
                Transaction prior = existing.get();
                if (!samePayment(prior, payment)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment ID already has a different payload.");
                }
                Optional<InvestigationCase> existingCase = data.cases().stream()
                        .filter(c -> c.alert().transactionId().equals(payment.id())).findFirst();
                String caseId = existingCase.map(InvestigationCase::id).orElse(null);
                List<Trigger> triggers = existingCase.map(c -> c.alert().triggers()).orElse(List.of());
                MlAssessment ml = mlEngine.assess(prior, data.payments());
                result.set(new Submission(prior, caseId, true, ml, triggers));
                return data;
            }
            List<Trigger> ruleTriggers = rules.evaluate(payment, data.payments(), activeRules.get());
            MlAssessment ml = mlEngine.assess(payment, data.payments());

            List<Trigger> allTriggers = new ArrayList<>(ruleTriggers);
            if (allTriggers.isEmpty() && mlEngine.settings().autoFlagHighRisk()
                    && ml.fraudProbability() >= mlEngine.settings().reviewThreshold()) {
                String topDrivers = ml.topAttributions().stream().limit(2)
                        .map(a -> "%s (%+.2f)".formatted(a.label(), a.contribution()))
                        .reduce((a, b) -> a + ", " + b).orElse("multi-feature deviation");
                allTriggers.add(new Trigger(Rule.ML_ANOMALY,
                        "ML ensemble %s scored %d/100 (%.1f%% probability, %s) exceeding %.0f%% review threshold; top drivers: %s."
                                .formatted(ml.modelVersion(), ml.riskScore(), ml.fraudProbability() * 100.0,
                                        ml.decisionBand().getLabel(), mlEngine.settings().reviewThreshold() * 100.0, topDrivers),
                        List.of()));
            }

            var payments = appended(data.payments(), payment);
            if (allTriggers.isEmpty()) {
                result.set(new Submission(payment, null, false, ml, List.of()));
                return new Snapshot(data.version(), payments, data.cases(), data.audit(), data.customRules(), data.customMl());
            }
            Instant now = Instant.now();
            var item = newCase(payment, List.copyOf(allTriggers), now);
            result.set(new Submission(payment, item.id(), false, ml, List.copyOf(allTriggers)));
            String actor = ruleTriggers.isEmpty() ? "ML Ensemble (" + ml.modelVersion() + ")" : "Rules + ML Engine";
            var audit = chainedEvent(data.audit(), item.id(), EventType.ALERT_CREATED, now, actor,
                    "Payment " + payment.id() + " flagged (ML risk " + ml.riskScore() + "/100).",
                    requestId, List.of(), null, null);
            return new Snapshot(data.version(), payments, appended(data.cases(), item),
                    appended(data.audit(), audit), data.customRules(), data.customMl());
        });
        recordLatency(t0);
        return result.get();
    }

    public ScoredTransaction scoreOnly(Transaction payment) {
        validateTimestamp(payment);
        long t0 = System.nanoTime();
        var data = workspace.read();
        List<Trigger> ruleTriggers = rules.evaluate(payment, data.payments(), activeRules.get());
        MlAssessment ml = mlEngine.assess(payment, data.payments());
        List<Trigger> allTriggers = new ArrayList<>(ruleTriggers);
        if (allTriggers.isEmpty() && mlEngine.settings().autoFlagHighRisk()
                && ml.fraudProbability() >= mlEngine.settings().reviewThreshold()) {
            allTriggers.add(new Trigger(Rule.ML_ANOMALY,
                    "ML ensemble %s scored %d/100 (%.1f%% probability).".formatted(
                            ml.modelVersion(), ml.riskScore(), ml.fraudProbability() * 100.0),
                    List.of()));
        }
        recordLatency(t0);
        return new ScoredTransaction(payment, null, null, ml, List.copyOf(allTriggers));
    }

    public BatchSubmissionResult submitBatch(List<Transaction> batch, String requestId) {
        List<Submission> results = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        int created = 0, duplicates = 0, flagged = 0;

        for (Transaction tx : batch) {
            try {
                Submission s = submit(tx, requestId);
                results.add(s);
                if (s.duplicate()) duplicates++;
                else {
                    created++;
                    if (s.caseId() != null) flagged++;
                }
            } catch (ResponseStatusException ex) {
                errors.add(tx.id() + ": " + ex.getReason());
            }
        }
        return new BatchSubmissionResult(batch.size(), created, duplicates, flagged, results, errors);
    }

    public SimulationResponse simulateScenario(String scenario, boolean ingest, String requestId) {
        String norm = scenario.toLowerCase(Locale.ROOT).strip();
        var data = workspace.read();
        Instant baseTime = data.payments().stream()
                .map(Transaction::occurredAt)
                .max(Comparator.naturalOrder())
                .orElse(Instant.parse("2026-10-12T14:00:00Z"))
                .plus(10, ChronoUnit.MINUTES);
        String tag = Long.toString(Math.abs(UUID.randomUUID().getMostSignificantBits()), 36)
                .toUpperCase(Locale.ROOT);
        if (tag.length() > 6) tag = tag.substring(0, 6);

        List<Transaction> generated = new ArrayList<>();
        String description;

        switch (norm) {
            case "card-testing" -> {
                description = "4 rapid declined card probes followed by 1 approved breakthrough on ACC-CT-" + tag;
                String acc = "ACC-CT-" + tag;
                String dev = "DEV-CT-" + tag;
                String ben = "SHOP-CT-" + tag;
                for (int i = 0; i < 4; i++) {
                    generated.add(new Transaction("SIM-CT-" + tag + "-" + (i + 1), acc, dev, ben,
                            new BigDecimal((350 + i * 75) + ".00"), baseTime.plus(i * 90L, ChronoUnit.SECONDS),
                            PaymentStatus.DECLINED));
                }
                generated.add(new Transaction("SIM-CT-" + tag + "-5", acc, dev, ben,
                        new BigDecimal("650.00"), baseTime.plus(400, ChronoUnit.SECONDS), PaymentStatus.APPROVED));
            }
            case "account-takeover" -> {
                description = "Baseline history followed by off-hours 02:15 UTC takeover from unrecognized device & new beneficiary";
                String acc = "ACC-ATO-" + tag;
                String homeDev = "DEV-HOME-" + tag;
                String homeBen = "VENDOR-HOME-" + tag;
                for (int i = 0; i < 3; i++) {
                    generated.add(new Transaction("SIM-ATO-" + tag + "-B" + (i + 1), acc, homeDev, homeBen,
                            new BigDecimal((1800 + i * 250) + ".00"), baseTime.minus(10 - i * 3, ChronoUnit.DAYS),
                            PaymentStatus.APPROVED));
                }
                Instant night = baseTime.plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS).plus(2, ChronoUnit.HOURS).plus(15, ChronoUnit.MINUTES);
                generated.add(new Transaction("SIM-ATO-" + tag + "-ATK", acc, "DEV-UNKNOWN-" + tag, "PAYEE-ROGUE-" + tag,
                        new BigDecimal("24500.00"), night, PaymentStatus.APPROVED));
            }
            case "mule-ring" -> {
                description = "Coordinated mule ring: 4 distinct accounts sharing 1 device funneling funds to 1 collector beneficiary (caught by ML & Graph)";
                String muleDev = "DEV-MULE-" + tag;
                String collector = "COL-MULE-" + tag;
                for (int i = 0; i < 4; i++) {
                    generated.add(new Transaction("SIM-MULE-" + tag + "-" + (i + 1), "ACC-MULE-" + tag + "-" + (i + 1),
                            muleDev, collector, new BigDecimal((4900 + i * 1100) + ".00"),
                            baseTime.plus(i * 4L, ChronoUnit.MINUTES), PaymentStatus.APPROVED));
                }
            }
            case "structuring" -> {
                description = "Threshold smurfing: 3 transfers sized INR 9,750–9,920 right below the INR 10,000 rule floor (caught by ML Ensemble)";
                String acc = "ACC-SMURF-" + tag;
                String dev = "DEV-SMURF-" + tag;
                String ben = "BEN-SMURF-" + tag;
                generated.add(new Transaction("SIM-SMF-" + tag + "-1", acc, dev, ben, new BigDecimal("9750.00"),
                        baseTime, PaymentStatus.APPROVED));
                generated.add(new Transaction("SIM-SMF-" + tag + "-2", acc, dev, ben, new BigDecimal("9890.00"),
                        baseTime.plus(3, ChronoUnit.MINUTES), PaymentStatus.APPROVED));
                generated.add(new Transaction("SIM-SMF-" + tag + "-3", acc, dev, ben, new BigDecimal("9920.00"),
                        baseTime.plus(6, ChronoUnit.MINUTES), PaymentStatus.APPROVED));
            }
            case "legitimate-invoice" -> {
                description = "Mature corporate account paying two distinct supplier invoices of equal amount on a trusted device";
                String acc = "ACC-CORP-" + tag;
                String dev = "DEV-CORP-" + tag;
                String ben = "SUPPLIER-CORP-" + tag;
                for (int i = 0; i < 4; i++) {
                    generated.add(new Transaction("SIM-INV-" + tag + "-H" + (i + 1), acc, dev, ben,
                            new BigDecimal((4200 + i * 300) + ".00"), baseTime.minus(12 - i * 3, ChronoUnit.DAYS),
                            PaymentStatus.APPROVED));
                }
                generated.add(new Transaction("SIM-INV-" + tag + "-1", acc, dev, ben, new BigDecimal("5500.00"),
                        baseTime, PaymentStatus.APPROVED));
                generated.add(new Transaction("SIM-INV-" + tag + "-2", acc, dev, ben, new BigDecimal("5500.00"),
                        baseTime.plus(2, ChronoUnit.HOURS), PaymentStatus.APPROVED));
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Unknown scenario: " + scenario + ". Try card-testing, account-takeover, mule-ring, structuring, or legitimate-invoice.");
        }

        List<Submission> results = new ArrayList<>();
        int flagged = 0;
        if (ingest) {
            for (Transaction tx : generated) {
                Submission s = submit(tx, requestId);
                results.add(s);
                if (s.caseId() != null && !s.duplicate()) flagged++;
            }
        } else {
            List<Transaction> rolling = new ArrayList<>(data.payments());
            for (Transaction tx : generated) {
                List<Trigger> rTrig = rules.evaluate(tx, rolling, activeRules.get());
                MlAssessment ml = mlEngine.assess(tx, rolling);
                List<Trigger> all = new ArrayList<>(rTrig);
                if (all.isEmpty() && ml.fraudProbability() >= mlEngine.settings().reviewThreshold()) {
                    all.add(new Trigger(Rule.ML_ANOMALY, "ML simulated anomaly (" + ml.riskScore() + "/100)", List.of()));
                }
                String simCase = all.isEmpty() ? null : "SIM-" + tx.id();
                if (simCase != null) flagged++;
                results.add(new Submission(tx, simCase, false, ml, all));
                rolling.add(tx);
            }
        }
        return new SimulationResponse(norm, description, generated.size(), flagged, results);
    }

    public List<AlertRow> alerts(CaseStatus status, Rule rule) {
        return alerts(status, rule, null, null, null);
    }

    public List<AlertRow> alerts(CaseStatus status, Rule rule, String query, DecisionBand band, Integer minRisk) {
        var data = workspace.read();
        var byId = new HashMap<String, Transaction>();
        data.payments().forEach(p -> byId.put(p.id(), p));
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);

        List<AlertRow> rows = new ArrayList<>();
        for (InvestigationCase c : data.cases()) {
            if (status != null && c.status() != status) continue;
            if (rule != null && c.alert().triggers().stream().noneMatch(t -> t.rule() == rule)) continue;
            Transaction tx = byId.get(c.alert().transactionId());
            if (tx == null) continue;
            if (!q.isEmpty() && !matchesQuery(c.id(), tx, q)) continue;
            MlAssessment ml = mlEngine.assess(tx, data.payments());
            if (band != null && ml.decisionBand() != band) continue;
            if (minRisk != null && ml.riskScore() < minRisk) continue;
            rows.add(new AlertRow(c.id(), c.status(), c.alert(), tx, ml));
        }
        rows.sort(Comparator.comparing((AlertRow r) -> r.alert().createdAt()).reversed()
                .thenComparing(AlertRow::caseId));
        return rows;
    }

    public List<ScoredTransaction> transactions(String query, DecisionBand band) {
        var data = workspace.read();
        Map<String, InvestigationCase> caseByTx = new HashMap<>();
        data.cases().forEach(c -> caseByTx.put(c.alert().transactionId(), c));
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);

        List<ScoredTransaction> list = new ArrayList<>();
        List<Transaction> sorted = data.payments().stream()
                .sorted(Comparator.comparing(Transaction::occurredAt).reversed().thenComparing(Transaction::id))
                .toList();
        for (Transaction tx : sorted) {
            if (!q.isEmpty() && !matchesQuery(tx.id(), tx, q)) continue;
            InvestigationCase c = caseByTx.get(tx.id());
            MlAssessment ml = mlEngine.assess(tx, data.payments());
            if (band != null && ml.decisionBand() != band) continue;
            List<Trigger> triggers = c != null ? c.alert().triggers() : List.of();
            list.add(new ScoredTransaction(tx, c != null ? c.id() : null, c != null ? c.status() : null, ml, triggers));
        }
        return list;
    }

    public CaseView detail(String id) {
        var data = workspace.read();
        var item = find(data, id);
        var payment = data.payments().stream().filter(p -> p.id().equals(item.alert().transactionId()))
                .findFirst().orElseThrow();
        var activity = data.payments().stream()
                .filter(p -> !p.id().equals(payment.id()) && p.accountId().equals(payment.accountId()))
                .filter(p -> !p.occurredAt().isAfter(payment.occurredAt())
                        && !p.occurredAt().isBefore(payment.occurredAt().minus(30, ChronoUnit.DAYS)))
                .sorted(Comparator.comparing(Transaction::occurredAt).reversed().thenComparing(Transaction::id))
                .limit(20).toList();
        MlAssessment ml = mlEngine.assess(payment, data.payments());
        GraphView graph = graphAnalyzer.caseGraph(payment, data.payments(), data.cases());
        return new CaseView(item, payment, activity, ml, graph.summary());
    }

    public GraphView caseGraph(String id) {
        var data = workspace.read();
        var item = find(data, id);
        var payment = data.payments().stream().filter(p -> p.id().equals(item.alert().transactionId()))
                .findFirst().orElseThrow();
        return graphAnalyzer.caseGraph(payment, data.payments(), data.cases());
    }

    public GraphView globalNetwork() {
        var data = workspace.read();
        return graphAnalyzer.globalNetwork(data.payments(), data.cases());
    }

    public CopilotAnswer ask(String id, Question input, String requestId) {
        var response = copilot.answer(detail(id), input.question(), requestId);
        var cited = response.findings().stream().flatMap(f -> f.sourceIds().stream()).distinct().toList();
        workspace.update(data -> {
            var record = chainedEvent(data.audit(), id, EventType.QUESTION_ANSWERED, Instant.now(), "Copilot",
                    "Evidence level " + response.evidenceLevel(), requestId, cited,
                    response.retrievalMicros(), response.generationMicros());
            return new Snapshot(data.version(), data.payments(), data.cases(),
                    appended(data.audit(), record), data.customRules(), data.customMl());
        });
        return response;
    }

    public CaseNote addNote(String id, NoteInput input, String requestId) {
        var note = new CaseNote("NOTE-" + UUID.randomUUID(), input.author().strip(), input.text().strip(), Instant.now());
        workspace.update(data -> {
            var item = find(data, id);
            var updated = new InvestigationCase(id, item.alert(), item.status(), appended(item.notes(), note), item.reviews());
            var audit = chainedEvent(data.audit(), id, EventType.NOTE_ADDED, note.recordedAt(), note.author(),
                    "Added note " + note.id() + ".", requestId, List.of(), null, null);
            return replace(data, updated, audit);
        });
        return note;
    }

    public ReviewDecision review(String id, ReviewInput input, String requestId) {
        if (input.outcome() == CaseStatus.OPEN) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a review outcome other than OPEN.");
        }
        var review = new ReviewDecision(input.outcome(), input.analyst().strip(), input.reason().strip(), Instant.now());
        workspace.update(data -> {
            var item = find(data, id);
            var updated = new InvestigationCase(id, item.alert(), review.outcome(), item.notes(), appended(item.reviews(), review));
            var audit = chainedEvent(data.audit(), id, EventType.REVIEW_RECORDED, review.recordedAt(), review.analyst(),
                    item.status() + " → " + review.outcome(), requestId, List.of(), null, null);
            return replace(data, updated, audit);
        });
        return review;
    }

    public List<AuditEvent> audit(String id) {
        var data = workspace.read();
        find(data, id);
        return data.audit().stream().filter(e -> e.caseId().equals(id))
                .sorted(Comparator.comparing(AuditEvent::recordedAt).reversed()).toList();
    }

    public AuditVerification verifyAuditChain(String id) {
        var data = workspace.read();
        find(data, id);
        List<AuditEvent> chronological = data.audit().stream()
                .filter(e -> e.caseId().equals(id))
                .sorted(Comparator.comparing(AuditEvent::recordedAt))
                .toList();
        return checkChain(id, chronological);
    }

    public CaseReport caseReport(String id) {
        CaseView view = detail(id);
        AuditVerification verification = verifyAuditChain(id);
        var item = view.investigation();
        var tx = view.payment();
        var ml = view.mlAssessment();

        StringBuilder md = new StringBuilder();
        md.append("# Investigation Dossier: ").append(item.id()).append("\n\n");
        md.append("- **Case Status:** ").append(item.status()).append("\n");
        md.append("- **Transaction ID:** ").append(tx.id()).append(" (").append(tx.paymentStatus()).append(")\n");
        md.append("- **Amount:** INR ").append(tx.amount()).append(" at ").append(tx.occurredAt()).append("\n");
        md.append("- **Entities:** Account `").append(tx.accountId()).append("` · Device `")
                .append(tx.deviceId()).append("` · Beneficiary `").append(tx.beneficiaryId()).append("`\n");
        if (ml != null) {
            md.append("- **ML Risk Score:** ").append(ml.riskScore()).append("/100 (")
                    .append(String.format(Locale.ROOT, "%.1f%%", ml.fraudProbability() * 100.0))
                    .append(" · ").append(ml.decisionBand().getLabel()).append(" · ").append(ml.modelVersion()).append(")\n");
        }
        if (view.graphSummary() != null) {
            md.append("- **Entity Linkage:** ").append(view.graphSummary().clusterRiskLevel())
                    .append(" (shared device accounts: ").append(view.graphSummary().sharedDeviceAccounts())
                    .append(", beneficiary fan-in: ").append(view.graphSummary().beneficiaryFanInAccounts()).append(")\n");
        }
        md.append("\n## Triggered Signals\n");
        for (Trigger t : item.alert().triggers()) {
            md.append("- **").append(t.rule().getLabel()).append("**: ").append(t.fact()).append("\n");
        }
        if (ml != null) {
            md.append("\n## Top ML Feature Attributions\n");
            for (var attr : ml.topAttributions()) {
                md.append("- ").append(attr.label()).append(": value=").append(attr.rawValue())
                        .append(", contribution=").append(String.format(Locale.ROOT, "%+.4f", attr.contribution()))
                        .append(" (").append(attr.direction()).append(")\n");
            }
        }
        md.append("\n## Audit Chain Verification\n");
        md.append("- **Valid:** ").append(verification.valid()).append(" · **Events:** ").append(verification.chainLength())
                .append(" · **Head Hash:** `").append(verification.headHash()).append("`\n");

        return new CaseReport(item.id(), Instant.now(), item.status(), tx, ml, view.graphSummary(),
                item.alert().triggers(), item.notes(), item.reviews(), verification, md.toString());
    }

    public String exportAlertsCsv(CaseStatus status, Rule rule) {
        List<AlertRow> rows = alerts(status, rule);
        StringBuilder csv = new StringBuilder("caseId,status,transactionId,accountId,deviceId,beneficiaryId,amountInr,occurredAt,paymentStatus,mlRiskScore,mlProbability,decisionBand,rules\n");
        for (AlertRow r : rows) {
            var tx = r.payment();
            var ml = r.mlAssessment();
            String ruleNames = r.alert().triggers().stream().map(t -> t.rule().name())
                    .reduce((a, b) -> a + "|" + b).orElse("");
            csv.append(csvEscape(r.caseId())).append(',')
                    .append(csvEscape(r.status().name())).append(',')
                    .append(csvEscape(tx.id())).append(',')
                    .append(csvEscape(tx.accountId())).append(',')
                    .append(csvEscape(tx.deviceId())).append(',')
                    .append(csvEscape(tx.beneficiaryId())).append(',')
                    .append(tx.amount().toPlainString()).append(',')
                    .append(csvEscape(tx.occurredAt().toString())).append(',')
                    .append(csvEscape(tx.paymentStatus().name())).append(',')
                    .append(ml != null ? ml.riskScore() : 0).append(',')
                    .append(ml != null ? String.format(Locale.ROOT, "%.4f", ml.fraudProbability()) : "0.0000").append(',')
                    .append(ml != null ? csvEscape(ml.decisionBand().name()) : "UNKNOWN").append(',')
                    .append(csvEscape(ruleNames)).append('\n');
        }
        return csv.toString();
    }

    public ModelStatus mlStatus() {
        return mlEngine.status();
    }

    public ModelStatus retrainMlFromReviews() {
        var data = workspace.read();
        Map<String, Transaction> byId = new HashMap<>();
        data.payments().forEach(p -> byId.put(p.id(), p));

        List<LabeledSample> feedback = new ArrayList<>();
        for (InvestigationCase c : data.cases()) {
            if (c.status() == CaseStatus.ESCALATED || c.status() == CaseStatus.CLOSED) {
                Transaction tx = byId.get(c.alert().transactionId());
                if (tx != null) {
                    int label = c.status() == CaseStatus.ESCALATED ? 1 : 0;
                    feedback.add(mlEngine.toFeedbackSample(tx, data.payments(), label, c.id()));
                }
            }
        }
        return mlEngine.retrain(feedback);
    }

    public ModelStatus updateMlConfig(MlConfigUpdate update) {
        ModelStatus status = mlEngine.updateConfig(update);
        MlSettings updated = mlEngine.settings();
        workspace.update(data -> new Snapshot(data.version(), data.payments(), data.cases(), data.audit(),
                data.customRules(), updated));
        return status;
    }

    public RuleSettings getRules() {
        return activeRules.get();
    }

    public RuleSettings updateRules(RuleConfigUpdate update) {
        RuleSettings curr = activeRules.get();
        RuleSettings next = new RuleSettings(
                update.velocityAttempts() != null ? update.velocityAttempts() : curr.velocityAttempts(),
                update.velocityMinutes() != null ? update.velocityMinutes() : curr.velocityMinutes(),
                update.historyDays() != null ? update.historyDays() : curr.historyDays(),
                update.largeMinHistory() != null ? update.largeMinHistory() : curr.largeMinHistory(),
                update.largeMinAmount() != null ? update.largeMinAmount() : curr.largeMinAmount(),
                update.largeMultiplier() != null ? update.largeMultiplier() : curr.largeMultiplier(),
                update.repeatHours() != null ? update.repeatHours() : curr.repeatHours()
        );
        activeRules.set(next);
        workspace.update(data -> new Snapshot(data.version(), data.payments(), data.cases(), data.audit(),
                next, data.customMl()));
        return next;
    }

    public AnalyticsOverview analyticsOverview() {
        var data = workspace.read();
        Map<String, InvestigationCase> caseByTx = new HashMap<>();
        data.cases().forEach(c -> caseByTx.put(c.alert().transactionId(), c));

        int open = 0, escalated = 0, closed = 0, mlOnly = 0;
        for (InvestigationCase c : data.cases()) {
            if (c.status() == CaseStatus.OPEN || c.status() == CaseStatus.NEEDS_MORE_INFORMATION) open++;
            else if (c.status() == CaseStatus.ESCALATED) escalated++;
            else if (c.status() == CaseStatus.CLOSED) closed++;

            boolean hasMlOnly = c.alert().triggers().stream().allMatch(t -> t.rule() == Rule.ML_ANOMALY);
            if (hasMlOnly) mlOnly++;
        }

        int[] bucketCounts = new int[5]; // 0-19, 20-39, 40-59, 60-79, 80-100
        double totalVol = 0.0, flaggedVol = 0.0, riskSum = 0.0;
        Map<String, Set<String>> deviceAccounts = new HashMap<>();
        Map<String, Set<String>> benAccounts = new HashMap<>();
        Map<String, List<Integer>> hourlyRisk = new TreeMap<>();
        Map<String, Integer> hourlyFlagged = new HashMap<>();
        Map<String, Integer> hourlyTotal = new HashMap<>();
        Map<Rule, List<Integer>> ruleScores = new EnumMap<>(Rule.class);
        Map<Rule, Integer> ruleCounts = new EnumMap<>(Rule.class);
        Map<Rule, Integer> ruleOpenCounts = new EnumMap<>(Rule.class);

        for (Transaction tx : data.payments()) {
            double amt = tx.amount().doubleValue();
            totalVol += amt;
            MlAssessment ml = mlEngine.assess(tx, data.payments());
            riskSum += ml.riskScore();

            int b = Math.min(4, ml.riskScore() / 20);
            bucketCounts[b]++;

            deviceAccounts.computeIfAbsent(tx.deviceId(), k -> new HashSet<>()).add(tx.accountId());
            benAccounts.computeIfAbsent(tx.beneficiaryId(), k -> new HashSet<>()).add(tx.accountId());

            String hKey = HOUR_FMT.format(tx.occurredAt());
            hourlyRisk.computeIfAbsent(hKey, k -> new ArrayList<>()).add(ml.riskScore());
            hourlyTotal.merge(hKey, 1, Integer::sum);

            InvestigationCase c = caseByTx.get(tx.id());
            if (c != null) {
                flaggedVol += amt;
                hourlyFlagged.merge(hKey, 1, Integer::sum);
                for (Trigger t : c.alert().triggers()) {
                    ruleCounts.merge(t.rule(), 1, Integer::sum);
                    if (c.status() == CaseStatus.OPEN || c.status() == CaseStatus.NEEDS_MORE_INFORMATION) {
                        ruleOpenCounts.merge(t.rule(), 1, Integer::sum);
                    }
                    ruleScores.computeIfAbsent(t.rule(), k -> new ArrayList<>()).add(ml.riskScore());
                }
            }
        }

        int highRiskDevices = (int) deviceAccounts.values().stream().filter(s -> s.size() >= 2).count();
        int highRiskBens = (int) benAccounts.values().stream().filter(s -> s.size() >= 2).count();

        List<RiskBucket> buckets = List.of(
                new RiskBucket("0–19 (Auto)", 0, 19, bucketCounts[0]),
                new RiskBucket("20–39 (Monitor)", 20, 39, bucketCounts[1]),
                new RiskBucket("40–59 (Challenge)", 40, 59, bucketCounts[2]),
                new RiskBucket("60–79 (Review)", 60, 79, bucketCounts[3]),
                new RiskBucket("80–100 (Critical)", 80, 100, bucketCounts[4])
        );

        List<RuleBreakdown> ruleBreakdown = new ArrayList<>();
        for (Rule r : Rule.values()) {
            int cnt = ruleCounts.getOrDefault(r, 0);
            int op = ruleOpenCounts.getOrDefault(r, 0);
            List<Integer> scores = ruleScores.getOrDefault(r, List.of());
            double avg = scores.isEmpty() ? 0.0 : scores.stream().mapToInt(Integer::intValue).average().orElse(0.0);
            ruleBreakdown.add(new RuleBreakdown(r.name(), r.getLabel(), cnt, op, round1(avg)));
        }

        List<HourlyPoint> trend = new ArrayList<>();
        List<String> allHours = new ArrayList<>(hourlyRisk.keySet());
        int from = Math.max(0, allHours.size() - 12);
        for (int i = from; i < allHours.size(); i++) {
            String hk = allHours.get(i);
            List<Integer> sc = hourlyRisk.get(hk);
            double avg = sc.stream().mapToInt(Integer::intValue).average().orElse(0.0);
            trend.add(new HourlyPoint(hk, hourlyTotal.getOrDefault(hk, 0), hourlyFlagged.getOrDefault(hk, 0), round1(avg)));
        }

        double meanRisk = data.payments().isEmpty() ? 0.0 : riskSum / data.payments().size();
        return new AnalyticsOverview(
                data.payments().size(), data.cases().size(), open, escalated, closed, mlOnly,
                round2(totalVol), round2(flaggedVol), round1(meanRisk), highRiskDevices, highRiskBens,
                buckets, ruleBreakdown, trend
        );
    }

    public SystemHealth systemHealth() {
        var data = workspace.read();
        boolean allValid = true;
        for (InvestigationCase c : data.cases()) {
            List<AuditEvent> chain = data.audit().stream()
                    .filter(e -> e.caseId().equals(c.id()))
                    .sorted(Comparator.comparing(AuditEvent::recordedAt))
                    .toList();
            if (!checkChain(c.id(), chain).valid()) {
                allValid = false;
                break;
            }
        }
        double[] pct = latencyPercentiles();
        var mem = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        ModelStatus ml = mlEngine.status();
        long uptime = Math.max(0L, Instant.now().getEpochSecond() - startedAt.getEpochSecond());

        return new SystemHealth(
                allValid ? "HEALTHY" : "DEGRADED",
                Instant.now(),
                uptime,
                workspace.workspacePath(),
                workspace.workspaceSizeBytes(),
                data.payments().size(),
                data.cases().size(),
                data.audit().size(),
                allValid,
                ml.version(),
                ml.ensembleMetrics().rocAuc(),
                scoredRequests.get(),
                round2(pct[0]),
                round2(pct[1]),
                mem.getUsed() / (1024L * 1024L),
                Math.max(1L, mem.getMax() / (1024L * 1024L)),
                boundary != null && boundary.isApiKeyEnabled()
        );
    }

    private AuditVerification checkChain(String caseId, List<AuditEvent> chronological) {
        String expectedPrev = "GENESIS";
        String head = "NONE";
        for (AuditEvent e : chronological) {
            if (e.eventHash() != null) {
                if (e.previousHash() != null && !e.previousHash().equals(expectedPrev)) {
                    return new AuditVerification(caseId, false, chronological.size(), head, Instant.now(),
                            "Hash chain discontinuity detected at " + e.type() + " (" + e.recordedAt() + ").");
                }
                String recomputed = computeEventHash(e, e.previousHash() != null ? e.previousHash() : expectedPrev);
                if (!recomputed.equals(e.eventHash())) {
                    return new AuditVerification(caseId, false, chronological.size(), head, Instant.now(),
                            "Event payload hash mismatch at " + e.type() + ".");
                }
                expectedPrev = e.eventHash();
                head = e.eventHash();
            }
        }
        return new AuditVerification(caseId, true, chronological.size(), head, Instant.now(),
                "SHA-256 audit hash chain verified (" + chronological.size() + " event(s)).");
    }

    private synchronized void recordLatency(long startNanos) {
        scoredRequests.incrementAndGet();
        double ms = (System.nanoTime() - startNanos) / 1_000_000.0;
        latencyRing[latencyCursor] = ms;
        latencyCursor = (latencyCursor + 1) % latencyRing.length;
        if (latencyCount < latencyRing.length) latencyCount++;
    }

    private synchronized double[] latencyPercentiles() {
        if (latencyCount == 0) return new double[]{0.0, 0.0};
        double[] copy = Arrays.copyOf(latencyRing, latencyCount);
        Arrays.sort(copy);
        double p50 = copy[(int) Math.floor(0.50 * (copy.length - 1))];
        double p95 = copy[(int) Math.floor(0.95 * (copy.length - 1))];
        return new double[]{p50, p95};
    }

    private static void validateTimestamp(Transaction payment) {
        if (payment.occurredAt().isBefore(Instant.parse("2000-01-01T00:00:00Z"))
                || !payment.occurredAt().isBefore(Instant.parse("2100-01-01T00:00:00Z"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "occurredAt must be in years 2000–2099.");
        }
    }

    private static boolean matchesQuery(String primaryId, Transaction tx, String q) {
        return primaryId.toLowerCase(Locale.ROOT).contains(q)
                || tx.id().toLowerCase(Locale.ROOT).contains(q)
                || tx.accountId().toLowerCase(Locale.ROOT).contains(q)
                || tx.deviceId().toLowerCase(Locale.ROOT).contains(q)
                || tx.beneficiaryId().toLowerCase(Locale.ROOT).contains(q);
    }

    private static Snapshot replace(Snapshot data, InvestigationCase updated, AuditEvent audit) {
        var cases = data.cases().stream().map(c -> c.id().equals(updated.id()) ? updated : c).toList();
        return new Snapshot(data.version(), data.payments(), cases, appended(data.audit(), audit),
                data.customRules(), data.customMl());
    }

    private static InvestigationCase find(Snapshot data, String id) {
        return data.cases().stream().filter(c -> c.id().equals(id)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Case was not found."));
    }

    private static boolean samePayment(Transaction left, Transaction right) {
        return left.accountId().equals(right.accountId()) && left.deviceId().equals(right.deviceId())
                && left.beneficiaryId().equals(right.beneficiaryId()) && left.amount().compareTo(right.amount()) == 0
                && left.occurredAt().equals(right.occurredAt()) && left.paymentStatus() == right.paymentStatus();
    }

    private static <T> List<T> appended(List<T> previous, T value) {
        var next = new ArrayList<>(previous);
        next.add(value);
        return List.copyOf(next);
    }

    private static String csvEscape(String value) {
        if (value == null) return "";
        String escaped = value.replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
