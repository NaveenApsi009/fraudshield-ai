package edu.classroom.fraud.ml;

import java.time.Instant;
import java.util.List;

public final class MlModels {
    private MlModels() {}

    public enum DecisionBand {
        AUTO_APPROVE("Auto approve"),
        MONITOR("Monitor"),
        STEP_UP_CHALLENGE("Step-up challenge"),
        MANUAL_REVIEW("Manual review"),
        CRITICAL_HOLD("Critical hold");

        private final String label;
        DecisionBand(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    public record FeatureContribution(
            String feature,
            String label,
            double rawValue,
            double standardizedValue,
            double contribution,
            String direction
    ) {}

    public record ModelBreakdown(
            double logisticProbability,
            double gbdtProbability,
            double isolationAnomalyScore,
            double calibratedEnsembleProbability,
            int riskScore
    ) {}

    public record MlAssessment(
            String modelVersion,
            double fraudProbability,
            int riskScore,
            DecisionBand decisionBand,
            ModelBreakdown breakdown,
            List<FeatureContribution> topAttributions,
            long inferenceMicros,
            List<String> riskSummaryTags
    ) {}

    public record CurvePoint(double x, double y) {}

    public record EvaluationMetrics(
            String modelName,
            double accuracy,
            double precision,
            double recall,
            double f1Score,
            double rocAuc,
            double prAuc,
            double brierScore,
            double threshold,
            int tp,
            int fp,
            int tn,
            int fn,
            List<CurvePoint> rocCurve,
            List<CurvePoint> prCurve
    ) {}

    public record FeatureImportance(
            String feature,
            String label,
            double importance,
            double meanAbsContribution
    ) {}

    public record TrainingSnapshot(
            String version,
            Instant trainedAt,
            int totalSamples,
            int feedbackCount,
            double rocAuc,
            double prAuc,
            double f1Score,
            double brierScore
    ) {}

    public record ModelStatus(
            String version,
            Instant trainedAt,
            int trainingSamples,
            int validationSamples,
            int analystFeedbackSamples,
            double reviewThreshold,
            double escalationThreshold,
            boolean autoFlagHighRisk,
            double lrWeight,
            double gbdtWeight,
            double iforestWeight,
            EvaluationMetrics ensembleMetrics,
            List<EvaluationMetrics> individualModels,
            List<FeatureImportance> featureImportances,
            List<TrainingSnapshot> trainingHistory
    ) {}

    public record MlConfigUpdate(
            Double reviewThreshold,
            Double escalationThreshold,
            Boolean autoFlagHighRisk,
            Double lrWeight,
            Double gbdtWeight,
            Double iforestWeight
    ) {}

    public record LabeledSample(
            String transactionId,
            String caseId,
            double[] features,
            int label,
            double weight,
            String source
    ) {}
}

