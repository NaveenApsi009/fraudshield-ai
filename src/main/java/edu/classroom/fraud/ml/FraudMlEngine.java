package edu.classroom.fraud.ml;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import static edu.classroom.fraud.Models.*;
import static edu.classroom.fraud.ml.MlModels.*;

/**
 * Production ML Risk Scoring & Governance Engine combining:
 * 1) L2-Regularized Logistic Regression
 * 2) Second-order Gradient Boosted Decision Trees (GBDT)
 * 3) Unsupervised Isolation Forest (iForest)
 * with calibrated ensemble blending, exact feature attributions, and live analyst-feedback retraining.
 */
@Service
public class FraudMlEngine {
    private final FeatureExtractor extractor;
    private volatile MlSettings config;
    private final List<LabeledSample> baseCorpus;
    private final List<TrainingSnapshot> trainingHistory = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger versionCounter = new AtomicInteger(1);

    private volatile TrainedBundle activeBundle;

    private record TrainedBundle(
            String version,
            Instant trainedAt,
            int trainCount,
            int validationCount,
            int feedbackCount,
            LogisticRegressionModel logisticModel,
            GradientBoostedTreesModel gbdtModel,
            IsolationForestModel isolationForest,
            EvaluationMetrics ensembleMetrics,
            List<EvaluationMetrics> individualModels,
            List<FeatureImportance> featureImportances
    ) {}

    public FraudMlEngine() {
        this(new FeatureExtractor(), MlSettings.defaults());
    }

    @Autowired
    public FraudMlEngine(FeatureExtractor extractor, MlSettings settings) {
        this.extractor = extractor;
        this.config = settings;
        this.baseCorpus = SyntheticTrainingCorpus.generate(extractor, 20261210L);
        this.activeBundle = trainBundle(List.of(), settings, "v2.0-ensemble");
        recordSnapshot(this.activeBundle);
    }

    public MlAssessment assess(Transaction tx, List<Transaction> ledger) {
        long start = System.nanoTime();
        TrainedBundle bundle = activeBundle;
        MlSettings cfg = config;

        double[] features = extractor.extract(tx, ledger);
        double[] standardized = bundle.logisticModel().standardize(features);

        double pLr = bundle.logisticModel().predictProbability(features);
        double pGbdt = bundle.gbdtModel().predictProbability(features);
        double anomaly = bundle.isolationForest().anomalyScore(features);

        double blended = blend(pLr, pGbdt, anomaly, cfg);
        int riskScore = (int) Math.round(clamp01(blended) * 100.0);
        DecisionBand band = classifyBand(blended, cfg);

        double[] lrContrib = bundle.logisticModel().contributions(features);
        double[] gbdtContrib = bundle.gbdtModel().contributions(features);
        double totalWeight = Math.max(1e-6, cfg.lrWeight() + cfg.gbdtWeight());
        double wLrNorm = cfg.lrWeight() / totalWeight;
        double wGbdtNorm = cfg.gbdtWeight() / totalWeight;

        List<FeatureContribution> contributions = new ArrayList<>(FeatureExtractor.FEATURE_COUNT);
        for (int j = 0; j < FeatureExtractor.FEATURE_COUNT; j++) {
            double combinedContrib = wLrNorm * lrContrib[j] + wGbdtNorm * gbdtContrib[j];
            String dir = combinedContrib >= 0.02 ? "RISK_INCREASING"
                    : (combinedContrib <= -0.02 ? "RISK_MITIGATING" : "NEUTRAL");
            contributions.add(new FeatureContribution(
                    FeatureExtractor.FEATURE_NAMES.get(j),
                    FeatureExtractor.FEATURE_LABELS.get(j),
                    round3(features[j]),
                    round3(standardized[j]),
                    round4(combinedContrib),
                    dir
            ));
        }
        contributions.sort(Comparator.comparingDouble((FeatureContribution c) -> Math.abs(c.contribution())).reversed());
        List<FeatureContribution> top = contributions.stream().limit(6).toList();

        List<String> tags = deriveTags(features, anomaly, blended, cfg);
        long elapsedMicros = Math.max(1L, TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start));

        return new MlAssessment(
                bundle.version(),
                round4(blended),
                riskScore,
                band,
                new ModelBreakdown(round4(pLr), round4(pGbdt), round4(anomaly), round4(blended), riskScore),
                top,
                elapsedMicros,
                tags
        );
    }

    public synchronized ModelStatus retrain(List<LabeledSample> analystFeedback) {
        int nextMinor = versionCounter.incrementAndGet();
        String nextVersion = "v2." + nextMinor + "-ensemble";
        TrainedBundle updated = trainBundle(analystFeedback, config, nextVersion);
        this.activeBundle = updated;
        recordSnapshot(updated);
        return status();
    }

    public synchronized ModelStatus updateConfig(MlConfigUpdate update) {
        MlSettings curr = config;
        double rev = update.reviewThreshold() != null ? clampRange(update.reviewThreshold(), 0.05, 0.95) : curr.reviewThreshold();
        double esc = update.escalationThreshold() != null ? clampRange(update.escalationThreshold(), 0.10, 0.99) : curr.escalationThreshold();
        if (esc < rev) esc = Math.min(0.99, rev + 0.05);
        boolean autoFlag = update.autoFlagHighRisk() != null ? update.autoFlagHighRisk() : curr.autoFlagHighRisk();
        double wLr = update.lrWeight() != null ? clamp01(update.lrWeight()) : curr.lrWeight();
        double wGbdt = update.gbdtWeight() != null ? clamp01(update.gbdtWeight()) : curr.gbdtWeight();
        double wIf = update.iforestWeight() != null ? clamp01(update.iforestWeight()) : curr.iforestWeight();
        if (wLr + wGbdt + wIf <= 1e-6) {
            wLr = 0.30; wGbdt = 0.55; wIf = 0.15;
        }
        this.config = new MlSettings(rev, esc, autoFlag, wLr, wGbdt, wIf);
        // Re-evaluate metrics at updated threshold/weights without changing trained base models
        TrainedBundle b = this.activeBundle;
        this.activeBundle = evaluateBundle(b.version(), b.trainedAt(), b.trainCount(), b.validationCount(),
                b.feedbackCount(), b.logisticModel(), b.gbdtModel(), b.isolationForest(), this.config);
        return status();
    }

    public MlSettings settings() {
        return config;
    }

    public ModelStatus status() {
        TrainedBundle b = activeBundle;
        MlSettings cfg = config;
        List<TrainingSnapshot> historyCopy;
        synchronized (trainingHistory) {
            historyCopy = List.copyOf(trainingHistory);
        }
        return new ModelStatus(
                b.version(),
                b.trainedAt(),
                b.trainCount(),
                b.validationCount(),
                b.feedbackCount(),
                cfg.reviewThreshold(),
                cfg.escalationThreshold(),
                cfg.autoFlagHighRisk(),
                round3(cfg.lrWeight()),
                round3(cfg.gbdtWeight()),
                round3(cfg.iforestWeight()),
                b.ensembleMetrics(),
                b.individualModels(),
                b.featureImportances(),
                historyCopy
        );
    }

    public LabeledSample toFeedbackSample(Transaction tx, List<Transaction> ledger, int label, String caseId) {
        double[] features = extractor.extract(tx, ledger);
        // Analyst-verified labels carry elevated training weight (3.0) to steer retraining
        return new LabeledSample(tx.id(), caseId, features, label, 3.0, "analyst-review");
    }

    private TrainedBundle trainBundle(List<LabeledSample> feedback, MlSettings cfg, String version) {
        List<LabeledSample> trainPool = new ArrayList<>();
        List<LabeledSample> valPool = new ArrayList<>();

        // Stratified 80/20 split of base corpus
        int posIdx = 0;
        int negIdx = 0;
        for (LabeledSample s : baseCorpus) {
            if (s.label() == 1) {
                if (posIdx++ % 5 == 0) valPool.add(s);
                else trainPool.add(s);
            } else {
                if (negIdx++ % 5 == 0) valPool.add(s);
                else trainPool.add(s);
            }
        }
        // Incorporate analyst feedback samples into training (and validate if >= 5 feedback samples)
        int fIdx = 0;
        for (LabeledSample f : feedback) {
            if (feedback.size() >= 5 && fIdx++ % 5 == 0) valPool.add(f);
            else trainPool.add(f);
        }

        LogisticRegressionModel lr = LogisticRegressionModel.train(trainPool, 0.008, 420);
        GradientBoostedTreesModel gbdt = GradientBoostedTreesModel.train(trainPool, 48, 3, 0.16, 2026L + feedback.size());
        IsolationForestModel iforest = IsolationForestModel.train(trainPool, 64, 256, 4096L + feedback.size());

        return evaluateBundle(version, Instant.now(), trainPool.size(), valPool.size(), feedback.size(),
                lr, gbdt, iforest, cfg, valPool);
    }

    private TrainedBundle evaluateBundle(String version, Instant trainedAt, int trainCount, int valCount,
                                         int feedbackCount, LogisticRegressionModel lr, GradientBoostedTreesModel gbdt,
                                         IsolationForestModel iforest, MlSettings cfg) {
        List<LabeledSample> valPool = new ArrayList<>();
        int posIdx = 0, negIdx = 0;
        for (LabeledSample s : baseCorpus) {
            if (s.label() == 1) { if (posIdx++ % 5 == 0) valPool.add(s); }
            else { if (negIdx++ % 5 == 0) valPool.add(s); }
        }
        return evaluateBundle(version, trainedAt, trainCount, valCount, feedbackCount, lr, gbdt, iforest, cfg, valPool);
    }

    private TrainedBundle evaluateBundle(String version, Instant trainedAt, int trainCount, int valCount,
                                         int feedbackCount, LogisticRegressionModel lr, GradientBoostedTreesModel gbdt,
                                         IsolationForestModel iforest, MlSettings cfg, List<LabeledSample> valPool) {
        int m = valPool.size();
        double[] pLr = new double[m];
        double[] pGbdt = new double[m];
        double[] pIf = new double[m];
        double[] pEns = new double[m];
        int[] labels = new int[m];

        double[] meanAbsContrib = new double[FeatureExtractor.FEATURE_COUNT];
        for (int i = 0; i < m; i++) {
            var s = valPool.get(i);
            labels[i] = s.label();
            pLr[i] = lr.predictProbability(s.features());
            pGbdt[i] = gbdt.predictProbability(s.features());
            pIf[i] = iforest.anomalyScore(s.features());
            pEns[i] = blend(pLr[i], pGbdt[i], pIf[i], cfg);

            double[] cGbdt = gbdt.contributions(s.features());
            double[] cLr = lr.contributions(s.features());
            for (int j = 0; j < FeatureExtractor.FEATURE_COUNT; j++) {
                meanAbsContrib[j] += Math.abs(0.65 * cGbdt[j] + 0.35 * cLr[j]);
            }
        }
        for (int j = 0; j < FeatureExtractor.FEATURE_COUNT; j++) {
            meanAbsContrib[j] /= Math.max(1, m);
        }

        double thr = cfg.reviewThreshold();
        EvaluationMetrics ensMetrics = MlMetricsEvaluator.evaluate("Calibrated Ensemble", pEns, labels, thr);
        EvaluationMetrics gbdtMetrics = MlMetricsEvaluator.evaluate("Gradient Boosted Trees (48x3)", pGbdt, labels, thr);
        EvaluationMetrics lrMetrics = MlMetricsEvaluator.evaluate("L2 Logistic Regression", pLr, labels, thr);
        EvaluationMetrics ifMetrics = MlMetricsEvaluator.evaluate("Isolation Forest (64 trees)", pIf, labels, 0.58);

        double[] gbdtImp = gbdt.featureImportances();
        double[] lrMag = lr.featureMagnitudes();
        double maxLrMag = 1e-9;
        for (double v : lrMag) maxLrMag = Math.max(maxLrMag, v);

        List<FeatureImportance> importances = new ArrayList<>(FeatureExtractor.FEATURE_COUNT);
        for (int j = 0; j < FeatureExtractor.FEATURE_COUNT; j++) {
            double imp = 0.70 * gbdtImp[j] + 0.30 * (lrMag[j] / maxLrMag);
            importances.add(new FeatureImportance(
                    FeatureExtractor.FEATURE_NAMES.get(j),
                    FeatureExtractor.FEATURE_LABELS.get(j),
                    round4(imp),
                    round4(meanAbsContrib[j])
            ));
        }
        importances.sort(Comparator.comparingDouble(FeatureImportance::importance).reversed());

        return new TrainedBundle(
                version, trainedAt, trainCount, valCount, feedbackCount,
                lr, gbdt, iforest, ensMetrics,
                List.of(ensMetrics, gbdtMetrics, lrMetrics, ifMetrics),
                List.copyOf(importances)
        );
    }

    private void recordSnapshot(TrainedBundle bundle) {
        var em = bundle.ensembleMetrics();
        trainingHistory.add(new TrainingSnapshot(
                bundle.version(),
                bundle.trainedAt(),
                bundle.trainCount() + bundle.validationCount(),
                bundle.feedbackCount(),
                em.rocAuc(),
                em.prAuc(),
                em.f1Score(),
                em.brierScore()
        ));
    }

    private static double blend(double pLr, double pGbdt, double anomaly, MlSettings cfg) {
        double sumW = Math.max(1e-6, cfg.lrWeight() + cfg.gbdtWeight() + cfg.iforestWeight());
        // Rescale isolation forest score from [0.35..0.75] anomaly band into [0..1] risk contribution
        double scaledAnomaly = clamp01((anomaly - 0.38) / 0.36);
        double raw = (cfg.lrWeight() * pLr + cfg.gbdtWeight() * pGbdt + cfg.iforestWeight() * scaledAnomaly) / sumW;
        return clamp01(raw);
    }

    private static DecisionBand classifyBand(double prob, MlSettings cfg) {
        if (prob >= cfg.escalationThreshold()) return DecisionBand.CRITICAL_HOLD;
        if (prob >= cfg.reviewThreshold()) return DecisionBand.MANUAL_REVIEW;
        if (prob >= Math.max(0.25, cfg.reviewThreshold() - 0.22)) return DecisionBand.STEP_UP_CHALLENGE;
        if (prob >= 0.22) return DecisionBand.MONITOR;
        return DecisionBand.AUTO_APPROVE;
    }

    private static List<String> deriveTags(double[] f, double anomaly, double prob, MlSettings cfg) {
        List<String> tags = new ArrayList<>();
        if (f[3] >= 4) tags.add("Velocity Burst (" + (int) f[3] + "/10m)");
        if (f[17] > 0.5) tags.add("Decline-to-Approve Breakthrough");
        if (f[9] > 0.5) tags.add("New Device + New Beneficiary");
        if (f[11] >= 1.0) tags.add("Shared Device Ring (" + ((int) f[11] + 1) + " accounts)");
        if (f[12] >= 2.0) tags.add("Beneficiary Fan-In (" + ((int) f[12] + 1) + " senders)");
        if (f[15] >= 0.35) tags.add("Threshold Structuring Proximity");
        if (f[1] >= 3.0) tags.add(String.format(Locale.ROOT, "%.1fx Amount Baseline Spike", f[1]));
        if (f[14] >= 0.9) tags.add("Off-Hours Window");
        if (anomaly >= 0.62) tags.add("Out-of-Distribution Anomaly");
        if (f[10] >= 1.0 && f[7] == 0.0 && f[16] >= 0.6) tags.add("Known-Device Repeat Match");
        if (tags.isEmpty() && prob < cfg.reviewThreshold()) tags.add("Within Normal Behavioral Baseline");
        return List.copyOf(tags);
    }

    private static double clamp01(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static double clampRange(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}

