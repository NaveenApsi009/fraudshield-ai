package edu.classroom.fraud;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.classroom.fraud.ml.MlModels.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import static edu.classroom.fraud.Models.*;

/**
 * Grounded Fraud Investigation Copilot combining BM25-weighted hybrid token + synonym retrieval,
 * strict case-note isolation, ML risk & feature attribution grounding, graph risk facts,
 * and deterministic citation validation.
 */
@Service
public class CopilotService {
    private static final Logger log = LoggerFactory.getLogger(CopilotService.class);
    private static final Pattern WORD = Pattern.compile("[a-z0-9]+");
    private static final Set<String> STOP = Set.of("a", "an", "the", "is", "are", "it", "this", "that", "in",
            "at", "to", "of", "for", "from", "and", "with", "was", "were", "i", "my", "can", "you", "what",
            "why", "how", "which", "should", "about", "me", "tell", "do", "did", "happened", "case", "payment",
            "transaction", "please", "check", "investigate", "show");
    private static final Set<String> ALERT_WORDS = Set.of("flagged", "triggered", "alert", "rule", "rules");
    private static final Set<String> ML_WORDS = Set.of("ml", "model", "score", "probability", "risk", "shap",
            "feature", "features", "attribution", "attributions", "anomaly", "isolation", "gbdt", "logistic", "band");
    private static final Set<String> GRAPH_WORDS = Set.of("graph", "network", "ring", "mule", "shared", "cluster",
            "linkage", "fan");

    private static final Map<String, List<String>> SYNONYMS = Map.ofEntries(
            Map.entry("burst", List.of("velocity", "attempts", "rapid")),
            Map.entry("rapid", List.of("velocity", "attempts", "burst")),
            Map.entry("frequency", List.of("velocity", "attempts")),
            Map.entry("phone", List.of("device")),
            Map.entry("hardware", List.of("device")),
            Map.entry("payee", List.of("beneficiary")),
            Map.entry("vendor", List.of("beneficiary")),
            Map.entry("supplier", List.of("beneficiary", "invoice")),
            Map.entry("outlier", List.of("large", "transfer", "spike")),
            Map.entry("spike", List.of("large", "transfer", "amount")),
            Map.entry("huge", List.of("large", "amount")),
            Map.entry("duplicate", List.of("repeat", "invoice")),
            Map.entry("smurfing", List.of("structuring", "threshold")),
            Map.entry("ato", List.of("takeover", "new", "device"))
    );

    private final List<IndexedDocument> shared;
    private final Map<String, Double> idf;

    public CopilotService(ObjectMapper json) throws IOException {
        try (var input = new ClassPathResource("seed/knowledge.json").getInputStream()) {
            List<KnowledgeDocument> documents = json.readValue(input, new TypeReference<>() {});
            shared = documents.stream().map(CopilotService::index).toList();
            idf = computeIdf(shared);
        }
    }

    public CopilotAnswer answer(CaseView view, String question, String requestId) {
        long start = System.nanoTime();
        var query = tokens(question);
        boolean explainAlert = !Collections.disjoint(query, ALERT_WORDS);
        boolean explainMl = !Collections.disjoint(query, ML_WORDS);
        boolean explainGraph = !Collections.disjoint(query, GRAPH_WORDS);

        var searchWords = expandSynonyms(query);
        if (explainAlert) {
            view.investigation().alert().triggers().forEach(t -> searchWords.addAll(tokens(t.rule().name())));
        }
        var retrieved = search(view.investigation(), searchWords);
        long ranked = System.nanoTime();

        var findings = new ArrayList<Finding>();
        var sources = new LinkedHashMap<String, Source>();
        var checks = new LinkedHashSet<String>();
        var missing = new ArrayList<String>();
        EvidenceLevel level;
        String summary;

        if (query.isEmpty()) {
            level = EvidenceLevel.LIMITED;
            summary = "The question is broad. Specify the alert reason, ML risk score, entity linkage, or evidence you want to review.";
            missing.add("A specific event, rule, ML driver, or evidence item to investigate.");
        } else if (!explainAlert && !explainMl && !explainGraph && retrieved.isEmpty()) {
            level = EvidenceLevel.INSUFFICIENT;
            summary = "No relevant evidence was found in this case’s searchable material.";
            missing.add("A case note or reference document that addresses this question.");
        } else {
            boolean hasNote = retrieved.stream().anyMatch(doc -> doc.type() == SourceType.NOTE);
            boolean hasMl = view.mlAssessment() != null && (explainAlert || explainMl);
            boolean hasGraph = view.graphSummary() != null && (explainAlert || explainGraph)
                    && (view.graphSummary().sharedDeviceAccounts() > 0 || view.graphSummary().beneficiaryFanInAccounts() > 0);
            boolean hasEvidence = explainAlert || hasNote || hasMl || hasGraph;

            level = hasEvidence ? EvidenceLevel.SUFFICIENT : EvidenceLevel.LIMITED;

            if (explainAlert) {
                for (var trigger : view.investigation().alert().triggers()) {
                    String id = "FACT-" + view.investigation().alert().id() + "-" + trigger.rule();
                    sources.put(id, new Source(id, trigger.rule().getLabel(), SourceType.CASE_FACT, trigger.fact()));
                    findings.add(new Finding(trigger.fact(), List.of(id)));
                }
                checks.add("Compare the flagged payment and the related activity before recording your decision.");
            }

            if (hasMl) {
                MlAssessment ml = view.mlAssessment();
                String mlId = "FACT-ML-" + view.payment().id();
                String topDrivers = ml.topAttributions().stream().limit(3)
                        .map(a -> "%s (%+.3f)".formatted(a.label(), a.contribution()))
                        .collect(Collectors.joining(", "));
                String mlFact = String.format(Locale.ROOT,
                        "ML Ensemble (%s) scored INR %s at %d/100 (%.1f%% calibrated fraud probability, %s band). "
                                + "Sub-models: GBDT %.1f%%, Logistic %.1f%%, Isolation Forest anomaly %.1f%%. Top drivers: %s.",
                        ml.modelVersion(), view.payment().amount(), ml.riskScore(), ml.fraudProbability() * 100.0,
                        ml.decisionBand().getLabel(), ml.breakdown().gbdtProbability() * 100.0,
                        ml.breakdown().logisticProbability() * 100.0, ml.breakdown().isolationAnomalyScore() * 100.0,
                        topDrivers);
                sources.put(mlId, new Source(mlId, "ML Risk Assessment (" + ml.modelVersion() + ")", SourceType.CASE_FACT, mlFact));
                findings.add(new Finding(mlFact, List.of(mlId)));
                checks.add("Verify the top ML feature attributions against customer session and payment telemetry.");
            }

            if (hasGraph) {
                NetworkSummary g = view.graphSummary();
                String graphId = "FACT-GRAPH-" + view.payment().id();
                String graphFact = String.format(Locale.ROOT,
                        "Entity graph linkage status %s: device %s shared across %d other account(s), beneficiary %s has fan-in from %d other account(s), %d connected node(s).",
                        g.clusterRiskLevel(), view.payment().deviceId(), g.sharedDeviceAccounts(),
                        view.payment().beneficiaryId(), g.beneficiaryFanInAccounts(), g.totalConnectedNodes());
                sources.put(graphId, new Source(graphId, "Entity Link Network Summary", SourceType.CASE_FACT, graphFact));
                findings.add(new Finding(graphFact, List.of(graphId)));
                checks.add("Inspect the Entity Link Graph for coordinated mule accounts or shared device clusters.");
            }

            for (var document : retrieved) {
                var source = source(document);
                sources.put(source.id(), source);
                findings.add(new Finding(source.excerpt(), List.of(source.id())));
                checks.addAll(document.recommendedChecks());
            }

            summary = buildSummary(view, explainAlert, explainMl, explainGraph, hasNote, hasEvidence);

            if (!explainAlert && !explainMl && !explainGraph) {
                missing.add(hasEvidence ? "Independent verification of the analyst notes, where applicable."
                        : "A case-specific record that confirms whether the reference material applies.");
            } else {
                missing.add("Customer authorization or out-of-band corroboration of the payment intent.");
            }
        }
        if (checks.isEmpty()) checks.add("Narrow the question or add a verified case note before continuing.");
        validateCitations(findings, sources);
        var answer = new CopilotAnswer(requestId, level, summary, List.copyOf(findings), List.copyOf(checks),
                List.copyOf(missing), List.copyOf(sources.values()), retrieved.stream().map(CopilotService::source).toList(),
                micros(ranked - start), micros(System.nanoTime() - ranked));
        log.info("requestId={} caseId={} evidence={} retrievalMicros={} generationMicros={} citedSourceIds={}",
                requestId, view.investigation().id(), level, answer.retrievalMicros(), answer.generationMicros(), sources.keySet());
        return answer;
    }

    private String buildSummary(CaseView view, boolean explainAlert, boolean explainMl, boolean explainGraph,
                                boolean hasNote, boolean hasEvidence) {
        if (explainAlert) {
            if (view.mlAssessment() != null) {
                return String.format(Locale.ROOT,
                        "Recorded rule signals and ML ensemble assessment (%d/100 · %s) for %s (INR %s). An analyst must verify underlying intent.",
                        view.mlAssessment().riskScore(), view.mlAssessment().decisionBand().getLabel(),
                        view.payment().id(), view.payment().amount());
            }
            return "Recorded rule signals for " + view.payment().id() + ". An analyst must verify what caused the activity.";
        }
        if (explainMl && view.mlAssessment() != null) {
            return String.format(Locale.ROOT,
                    "ML Ensemble %s assigned %s a risk score of %d/100 (%.1f%% probability, %s) with grounded feature attributions.",
                    view.mlAssessment().modelVersion(), view.payment().id(), view.mlAssessment().riskScore(),
                    view.mlAssessment().fraudProbability() * 100.0, view.mlAssessment().decisionBand().getLabel());
        }
        if (explainGraph && view.graphSummary() != null) {
            return String.format(Locale.ROOT,
                    "Entity network analysis classified %s as %s (%d shared-device links, %d beneficiary fan-in accounts).",
                    view.payment().id(), view.graphSummary().clusterRiskLevel(),
                    view.graphSummary().sharedDeviceAccounts(), view.graphSummary().beneficiaryFanInAccounts());
        }
        return hasNote || hasEvidence
                ? "Relevant case notes and reference material were found."
                : "The search found reference material. The case needs direct evidence for this question.";
    }

    private List<KnowledgeDocument> search(InvestigationCase item, Set<String> query) {
        if (query.isEmpty()) return List.of();
        record Hit(KnowledgeDocument document, double score) {}
        var documents = new ArrayList<>(shared);
        for (var note : item.notes()) {
            var document = new KnowledgeDocument(note.id(), "Case note by " + note.author(), SourceType.NOTE,
                    note.text(), List.of(), List.of());
            documents.add(index(document));
        }
        return documents.stream().map(d -> new Hit(d.document(), score(d, query)))
                .filter(h -> h.score() > 0.0)
                .sorted(Comparator.comparingDouble(Hit::score).reversed().thenComparing(h -> h.document().id()))
                .limit(3).map(Hit::document).toList();
    }

    private double score(IndexedDocument document, Set<String> query) {
        double score = 0.0;
        for (String token : query) {
            double weight = idf.getOrDefault(token, 1.4);
            if (document.title().contains(token)) score += 3.0 * weight;
            if (document.keywords().contains(token)) score += 4.0 * weight;
            if (document.text().contains(token)) {
                score += (document.document().type() == SourceType.NOTE ? 6.0 : 1.0) * weight;
            }
        }
        return score;
    }

    private static Map<String, Double> computeIdf(List<IndexedDocument> docs) {
        Map<String, Integer> df = new HashMap<>();
        for (var d : docs) {
            Set<String> all = new HashSet<>();
            all.addAll(d.title());
            all.addAll(d.keywords());
            all.addAll(d.text());
            for (String t : all) df.merge(t, 1, Integer::sum);
        }
        Map<String, Double> map = new HashMap<>();
        int n = Math.max(1, docs.size());
        for (var e : df.entrySet()) {
            double val = Math.log(1.0 + (n - e.getValue() + 0.5) / (e.getValue() + 0.5));
            map.put(e.getKey(), Math.max(0.8, val));
        }
        return map;
    }

    private static IndexedDocument index(KnowledgeDocument document) {
        return new IndexedDocument(document, tokens(document.title()), tokens(document.text()),
                tokens(String.join(" ", document.keywords())));
    }

    private static Set<String> tokens(String text) {
        return WORD.matcher(text.toLowerCase(Locale.ROOT)).results().map(match -> match.group())
                .filter(word -> word.length() > 1 && !STOP.contains(word)).collect(Collectors.toSet());
    }

    private static Set<String> expandSynonyms(Set<String> base) {
        Set<String> expanded = new HashSet<>(base);
        for (String tok : base) {
            List<String> syns = SYNONYMS.get(tok);
            if (syns != null) expanded.addAll(syns);
        }
        return expanded;
    }

    private static Source source(KnowledgeDocument document) {
        var text = document.text();
        int length = text.codePointCount(0, text.length());
        String excerpt = length <= 250 ? text : text.substring(0, text.offsetByCodePoints(0, 247)) + "…";
        return new Source(document.id(), document.title(), document.type(), excerpt);
    }

    private static void validateCitations(List<Finding> findings, Map<String, Source> sources) {
        for (var finding : findings) {
            if (finding.sourceIds().isEmpty() || !sources.keySet().containsAll(finding.sourceIds())) {
                throw new IllegalStateException("Finding has an invalid or missing source.");
            }
        }
    }

    private static long micros(long nanos) {
        return TimeUnit.NANOSECONDS.toMicros(nanos);
    }

    private record IndexedDocument(KnowledgeDocument document, Set<String> title, Set<String> text,
                                   Set<String> keywords) {}
}
