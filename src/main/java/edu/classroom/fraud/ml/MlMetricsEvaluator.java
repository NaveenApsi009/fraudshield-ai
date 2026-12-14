package edu.classroom.fraud.ml;

import java.util.*;

/**
 * Evaluates binary fraud classifiers on hold-out validation sets:
 * ROC-AUC, PR-AUC, F1, precision, recall, Brier score, confusion matrix, and curve points.
 */
public final class MlMetricsEvaluator {
    private MlMetricsEvaluator() {}

    public static MlModels.EvaluationMetrics evaluate(String modelName, double[] probabilities, int[] labels, double threshold) {
        int n = labels.length;
        int tp = 0, fp = 0, tn = 0, fn = 0;
        double brierSum = 0.0;

        for (int i = 0; i < n; i++) {
            double p = clamp01(probabilities[i]);
            int y = labels[i];
            brierSum += (p - y) * (p - y);
            boolean pred = p >= threshold;
            if (pred && y == 1) tp++;
            else if (pred && y == 0) fp++;
            else if (!pred && y == 0) tn++;
            else fn++;
        }

        double accuracy = n == 0 ? 0.0 : (double) (tp + tn) / n;
        double precision = (tp + fp) == 0 ? 0.0 : (double) tp / (tp + fp);
        double recall = (tp + fn) == 0 ? 0.0 : (double) tp / (tp + fn);
        double f1 = (precision + recall) == 0.0 ? 0.0 : (2.0 * precision * recall) / (precision + recall);
        double brier = n == 0 ? 0.0 : brierSum / n;

        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> Double.compare(probabilities[b], probabilities[a]));

        int totalPos = tp + fn;
        int totalNeg = fp + tn;

        List<MlModels.CurvePoint> fullRoc = new ArrayList<>();
        List<MlModels.CurvePoint> fullPr = new ArrayList<>();
        fullRoc.add(new MlModels.CurvePoint(0.0, 0.0));
        fullPr.add(new MlModels.CurvePoint(0.0, 1.0));

        int cumTp = 0;
        int cumFp = 0;
        for (int k = 0; k < n; k++) {
            int idx = order[k];
            if (labels[idx] == 1) cumTp++;
            else cumFp++;

            boolean lastInTie = (k == n - 1) || Double.compare(probabilities[idx], probabilities[order[k + 1]]) != 0;
            if (lastInTie) {
                double fpr = totalNeg == 0 ? 0.0 : (double) cumFp / totalNeg;
                double tpr = totalPos == 0 ? 0.0 : (double) cumTp / totalPos;
                double prec = (cumTp + cumFp) == 0 ? 1.0 : (double) cumTp / (cumTp + cumFp);
                fullRoc.add(new MlModels.CurvePoint(fpr, tpr));
                fullPr.add(new MlModels.CurvePoint(tpr, prec));
            }
        }
        fullRoc.add(new MlModels.CurvePoint(1.0, 1.0));

        double rocAuc = trapezoidArea(fullRoc);
        double prAuc = prArea(fullPr);

        return new MlModels.EvaluationMetrics(
                modelName,
                round4(accuracy),
                round4(precision),
                round4(recall),
                round4(f1),
                round4(rocAuc),
                round4(prAuc),
                round4(brier),
                round4(threshold),
                tp, fp, tn, fn,
                downsample(fullRoc, 28),
                downsample(fullPr, 28)
        );
    }

    private static double trapezoidArea(List<MlModels.CurvePoint> pts) {
        double area = 0.0;
        for (int i = 1; i < pts.size(); i++) {
            double dx = pts.get(i).x() - pts.get(i - 1).x();
            double avgY = 0.5 * (pts.get(i).y() + pts.get(i - 1).y());
            area += dx * avgY;
        }
        return clamp01(area);
    }

    private static double prArea(List<MlModels.CurvePoint> pts) {
        double area = 0.0;
        for (int i = 1; i < pts.size(); i++) {
            double dRecall = pts.get(i).x() - pts.get(i - 1).x();
            double avgPrec = 0.5 * (pts.get(i).y() + pts.get(i - 1).y());
            area += Math.max(0.0, dRecall) * avgPrec;
        }
        return clamp01(area);
    }

    private static List<MlModels.CurvePoint> downsample(List<MlModels.CurvePoint> pts, int target) {
        if (pts.size() <= target) return pts.stream()
                .map(p -> new MlModels.CurvePoint(round4(p.x()), round4(p.y()))).toList();
        List<MlModels.CurvePoint> sampled = new ArrayList<>(target);
        for (int i = 0; i < target; i++) {
            int idx = (int) Math.round(i * (pts.size() - 1.0) / (target - 1.0));
            var p = pts.get(idx);
            sampled.add(new MlModels.CurvePoint(round4(p.x()), round4(p.y())));
        }
        return sampled;
    }

    private static double clamp01(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}

