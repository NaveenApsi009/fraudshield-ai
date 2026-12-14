package edu.classroom.fraud.ml;

import java.util.List;

/**
 * L2-regularized Logistic Regression trained with momentum gradient descent
 * and z-score feature standardization. Produces calibrated probabilities and exact
 * additive log-odds feature attributions.
 */
public final class LogisticRegressionModel {
    private final double[] means;
    private final double[] stds;
    private final double[] weights;
    private final double bias;

    private LogisticRegressionModel(double[] means, double[] stds, double[] weights, double bias) {
        this.means = means;
        this.stds = stds;
        this.weights = weights;
        this.bias = bias;
    }

    public static LogisticRegressionModel train(List<MlModels.LabeledSample> samples, double l2Lambda, int epochs) {
        int n = samples.size();
        int d = FeatureExtractor.FEATURE_COUNT;
        double[] means = new double[d];
        double[] stds = new double[d];

        for (var s : samples) {
            for (int j = 0; j < d; j++) means[j] += s.features()[j];
        }
        for (int j = 0; j < d; j++) means[j] /= Math.max(1, n);

        for (var s : samples) {
            for (int j = 0; j < d; j++) {
                double diff = s.features()[j] - means[j];
                stds[j] += diff * diff;
            }
        }
        for (int j = 0; j < d; j++) {
            stds[j] = Math.max(1e-3, Math.sqrt(stds[j] / Math.max(1, n)));
        }

        double posWeight = computePositiveWeight(samples);
        double[][] xStd = new double[n][d];
        double[] y = new double[n];
        double[] wSample = new double[n];
        for (int i = 0; i < n; i++) {
            var s = samples.get(i);
            for (int j = 0; j < d; j++) {
                xStd[i][j] = clamp((s.features()[j] - means[j]) / stds[j], -8.0, 8.0);
            }
            y[i] = s.label();
            wSample[i] = s.weight() * (s.label() == 1 ? posWeight : 1.0);
        }

        double[] weights = new double[d];
        double bias = 0.0;
        double[] velW = new double[d];
        double velB = 0.0;
        double lr = 0.10;
        double momentum = 0.85;

        for (int epoch = 0; epoch < epochs; epoch++) {
            double[] gradW = new double[d];
            double gradB = 0.0;
            double totalWeight = 0.0;

            for (int i = 0; i < n; i++) {
                double logit = bias;
                for (int j = 0; j < d; j++) logit += weights[j] * xStd[i][j];
                double p = sigmoid(logit);
                double err = (p - y[i]) * wSample[i];
                gradB += err;
                for (int j = 0; j < d; j++) gradW[j] += err * xStd[i][j];
                totalWeight += wSample[i];
            }

            double inv = 1.0 / Math.max(1.0, totalWeight);
            double step = lr / (1.0 + epoch * 0.002);
            velB = momentum * velB + step * (gradB * inv);
            bias -= velB;
            for (int j = 0; j < d; j++) {
                double g = gradW[j] * inv + l2Lambda * weights[j];
                velW[j] = momentum * velW[j] + step * g;
                weights[j] -= velW[j];
            }
        }
        return new LogisticRegressionModel(means, stds, weights, bias);
    }

    public double predictProbability(double[] features) {
        double logit = bias;
        for (int j = 0; j < weights.length; j++) {
            double z = clamp((features[j] - means[j]) / stds[j], -8.0, 8.0);
            logit += weights[j] * z;
        }
        return sigmoid(logit);
    }

    public double[] standardize(double[] features) {
        double[] z = new double[weights.length];
        for (int j = 0; j < weights.length; j++) {
            z[j] = clamp((features[j] - means[j]) / stds[j], -8.0, 8.0);
        }
        return z;
    }

    public double[] contributions(double[] features) {
        double[] c = new double[weights.length];
        for (int j = 0; j < weights.length; j++) {
            double z = clamp((features[j] - means[j]) / stds[j], -8.0, 8.0);
            c[j] = weights[j] * z;
        }
        return c;
    }

    public double[] featureMagnitudes() {
        double[] mag = new double[weights.length];
        for (int j = 0; j < weights.length; j++) {
            mag[j] = Math.abs(weights[j]);
        }
        return mag;
    }

    private static double computePositiveWeight(List<MlModels.LabeledSample> samples) {
        double pos = 0;
        double neg = 0;
        for (var s : samples) {
            if (s.label() == 1) pos += s.weight();
            else neg += s.weight();
        }
        if (pos <= 0 || neg <= 0) return 1.0;
        return Math.min(2.8, Math.max(1.0, (neg / pos) * 0.65));
    }

    private static double sigmoid(double logit) {
        double clamped = clamp(logit, -20.0, 20.0);
        return 1.0 / (1.0 + Math.exp(-clamped));
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}

