package edu.classroom.fraud;

import edu.classroom.fraud.ml.FeatureExtractor;
import edu.classroom.fraud.ml.FraudMlEngine;
import edu.classroom.fraud.ml.MlModels.*;
import edu.classroom.fraud.ml.MlSettings;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static edu.classroom.fraud.Models.*;
import static org.assertj.core.api.Assertions.assertThat;

class FraudMlEngineTest {

    @Test
    void trainedEnsembleAchievesStrongHoldOutMetricsAndValidProbabilities() {
        FraudMlEngine engine = new FraudMlEngine(new FeatureExtractor(), MlSettings.defaults());
        ModelStatus status = engine.status();

        System.out.printf(java.util.Locale.ROOT,
                "ML Validation (%s): ROC-AUC=%.4f PR-AUC=%.4f F1=%.4f Prec=%.4f Rec=%.4f Brier=%.4f%n",
                status.version(), status.ensembleMetrics().rocAuc(), status.ensembleMetrics().prAuc(),
                status.ensembleMetrics().f1Score(), status.ensembleMetrics().precision(),
                status.ensembleMetrics().recall(), status.ensembleMetrics().brierScore());
        assertThat(status.trainingSamples()).isGreaterThan(1000);
        assertThat(status.validationSamples()).isGreaterThan(250);
        assertThat(status.ensembleMetrics().rocAuc()).isGreaterThanOrEqualTo(0.88);
        assertThat(status.ensembleMetrics().prAuc()).isGreaterThanOrEqualTo(0.82);
        assertThat(status.ensembleMetrics().f1Score()).isGreaterThanOrEqualTo(0.75);
        assertThat(status.ensembleMetrics().brierScore()).isLessThanOrEqualTo(0.15);
        assertThat(status.individualModels()).hasSize(4);
        assertThat(status.featureImportances()).hasSize(FeatureExtractor.FEATURE_COUNT);
    }

    @Test
    void detectsSubtleMuleRingAndAccountTakeoverBetterThanLegitimateRepeat() {
        FraudMlEngine engine = new FraudMlEngine(new FeatureExtractor(), MlSettings.defaults());
        Instant base = Instant.parse("2026-11-10T10:00:00Z");

        // Mature corporate account history
        List<Transaction> ledger = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ledger.add(new Transaction("LEGIT-" + i, "ACC-CORP", "DEV-CORP", "SUP-CORP",
                    new BigDecimal("5500.00"), base.minus(15 - i * 3L, ChronoUnit.DAYS), PaymentStatus.APPROVED));
        }
        Transaction legitRepeat = new Transaction("LEGIT-REP", "ACC-CORP", "DEV-CORP", "SUP-CORP",
                new BigDecimal("5500.00"), base, PaymentStatus.APPROVED);
        MlAssessment legitScore = engine.assess(legitRepeat, ledger);

        // Mule device ring: 3 other accounts already used DEV-MULE
        for (int i = 1; i <= 3; i++) {
            ledger.add(new Transaction("MULE-HIST-" + i, "ACC-M" + i, "DEV-MULE", "COL-MULE",
                    new BigDecimal("8200.00"), base.minus(20 - i * 4L, ChronoUnit.MINUTES), PaymentStatus.APPROVED));
        }
        Transaction muleTx = new Transaction("MULE-NOW", "ACC-M4", "DEV-MULE", "COL-MULE",
                new BigDecimal("9850.00"), base.plus(2, ChronoUnit.MINUTES), PaymentStatus.APPROVED);
        MlAssessment muleScore = engine.assess(muleTx, ledger);

        assertThat(muleScore.fraudProbability()).isGreaterThan(legitScore.fraudProbability());
        assertThat(muleScore.riskScore()).isGreaterThanOrEqualTo(60);
        assertThat(muleScore.topAttributions()).isNotEmpty();
        assertThat(muleScore.breakdown().gbdtProbability()).isBetween(0.0, 1.0);
        assertThat(muleScore.breakdown().logisticProbability()).isBetween(0.0, 1.0);
        assertThat(muleScore.breakdown().isolationAnomalyScore()).isBetween(0.0, 1.0);
    }

    @Test
    void retrainAndConfigUpdateAdvanceVersionAndHistory() {
        FraudMlEngine engine = new FraudMlEngine(new FeatureExtractor(), MlSettings.defaults());
        Instant t = Instant.parse("2026-11-11T02:15:00Z");
        Transaction sampleTx = new Transaction("FB-1", "ACC-FB", "DEV-FB", "BEN-FB",
                new BigDecimal("25000.00"), t, PaymentStatus.APPROVED);

        var feedback = List.of(engine.toFeedbackSample(sampleTx, List.of(), 1, "CASE-FB-1"));
        ModelStatus retrained = engine.retrain(feedback);

        assertThat(retrained.version()).isEqualTo("v2.2-ensemble");
        assertThat(retrained.analystFeedbackSamples()).isEqualTo(1);
        assertThat(retrained.trainingHistory()).hasSize(2);

        ModelStatus tuned = engine.updateConfig(new MlConfigUpdate(0.55, 0.80, true, 0.25, 0.60, 0.15));
        assertThat(tuned.reviewThreshold()).isEqualTo(0.55);
        assertThat(tuned.escalationThreshold()).isEqualTo(0.80);
    }
}

