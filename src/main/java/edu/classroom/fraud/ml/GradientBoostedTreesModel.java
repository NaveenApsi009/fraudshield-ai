package edu.classroom.fraud.ml;

import java.util.*;

/**
 * Second-order Gradient Boosted Decision Tree (GBDT) classifier optimizing binary log-loss
 * with regularized Newton-Raphson leaf steps and exact Saabas path-based feature attributions.
 */
public final class GradientBoostedTreesModel {
    private static final class Node {
        final double expectedValue;
        int featureIndex = -1;
        double threshold;
        Node left;
        Node right;

        Node(double expectedValue) {
            this.expectedValue = expectedValue;
        }

        boolean isLeaf() {
            return featureIndex < 0;
        }
    }

    private final double baseLogOdds;
    private final List<Node> trees;
    private final double[] featureGainImportance;

    private GradientBoostedTreesModel(double baseLogOdds, List<Node> trees, double[] featureGainImportance) {
        this.baseLogOdds = baseLogOdds;
        this.trees = trees;
        this.featureGainImportance = featureGainImportance;
    }

    public static GradientBoostedTreesModel train(List<MlModels.LabeledSample> samples, int numTrees, int maxDepth,
                                                  double learningRate, long seed) {
        int n = samples.size();
        int d = FeatureExtractor.FEATURE_COUNT;
        double posW = 0.0;
        double totalW = 0.0;
        for (var s : samples) {
            if (s.label() == 1) posW += s.weight();
            totalW += s.weight();
        }
        double prior = clamp(posW / Math.max(1e-6, totalW), 0.02, 0.98);
        double baseLogOdds = Math.log(prior / (1.0 - prior));

        double[] rawMargin = new double[n];
        Arrays.fill(rawMargin, baseLogOdds);

        double[] gainImportance = new double[d];
        List<Node> trees = new ArrayList<>(numTrees);
        Random rng = new Random(seed);

        double regLambda = 1.2;
        double minChildHessian = 1.5;
        double minSplitGain = 0.02;

        for (int m = 0; m < numTrees; m++) {
            double[] grad = new double[n];
            double[] hess = new double[n];
            for (int i = 0; i < n; i++) {
                double p = sigmoid(rawMargin[i]);
                double w = samples.get(i).weight();
                grad[i] = w * (samples.get(i).label() - p);
                hess[i] = w * Math.max(1e-6, p * (1.0 - p));
            }

            int[] indices = new int[n];
            for (int i = 0; i < n; i++) indices[i] = i;

            List<Integer> featurePool = new ArrayList<>(d);
            for (int f = 0; f < d; f++) {
                if (rng.nextDouble() < 0.85) featurePool.add(f);
            }
            if (featurePool.isEmpty()) featurePool.add(0);

            Node root = buildTree(samples, indices, grad, hess, featurePool, 0, maxDepth,
                    learningRate, regLambda, minChildHessian, minSplitGain, gainImportance);
            trees.add(root);

            for (int i = 0; i < n; i++) {
                rawMargin[i] += predictTree(root, samples.get(i).features());
            }
        }

        double maxGain = 1e-9;
        for (double g : gainImportance) maxGain = Math.max(maxGain, g);
        for (int j = 0; j < d; j++) gainImportance[j] /= maxGain;

        return new GradientBoostedTreesModel(baseLogOdds, List.copyOf(trees), gainImportance);
    }

    private static Node buildTree(List<MlModels.LabeledSample> samples, int[] indices, double[] grad, double[] hess,
                                  List<Integer> features, int depth, int maxDepth, double eta,
                                  double regLambda, double minChildHess, double minGain, double[] gainImportance) {
        double sumG = 0.0;
        double sumH = 0.0;
        for (int idx : indices) {
            sumG += grad[idx];
            sumH += hess[idx];
        }
        double nodeVal = eta * (sumG / (sumH + regLambda));
        Node node = new Node(nodeVal);

        if (depth >= maxDepth || indices.length < 10) {
            return node;
        }

        double parentScore = (sumG * sumG) / (sumH + regLambda);
        double bestGain = minGain;
        int bestFeature = -1;
        double bestThreshold = 0.0;

        for (int f : features) {
            Integer[] sorted = new Integer[indices.length];
            for (int i = 0; i < indices.length; i++) sorted[i] = indices[i];
            Arrays.sort(sorted, Comparator.comparingDouble(i -> samples.get(i).features()[f]));

            double leftG = 0.0;
            double leftH = 0.0;
            for (int i = 0; i < sorted.length - 1; i++) {
                int idx = sorted[i];
                int nextIdx = sorted[i + 1];
                leftG += grad[idx];
                leftH += hess[idx];
                double vCurr = samples.get(idx).features()[f];
                double vNext = samples.get(nextIdx).features()[f];
                if (vNext - vCurr < 1e-9) continue;

                double rightG = sumG - leftG;
                double rightH = sumH - leftH;
                if (leftH < minChildHess || rightH < minChildHess) continue;

                double gain = 0.5 * ((leftG * leftG) / (leftH + regLambda)
                        + (rightG * rightG) / (rightH + regLambda) - parentScore);
                if (gain > bestGain) {
                    bestGain = gain;
                    bestFeature = f;
                    bestThreshold = 0.5 * (vCurr + vNext);
                }
            }
        }

        if (bestFeature < 0) {
            return node;
        }

        gainImportance[bestFeature] += bestGain;
        final int chosenFeature = bestFeature;
        final double chosenThreshold = bestThreshold;

        int leftCount = 0;
        for (int idx : indices) {
            if (samples.get(idx).features()[chosenFeature] <= chosenThreshold) leftCount++;
        }
        int[] leftIndices = new int[leftCount];
        int[] rightIndices = new int[indices.length - leftCount];
        int li = 0, ri = 0;
        for (int idx : indices) {
            if (samples.get(idx).features()[chosenFeature] <= chosenThreshold) leftIndices[li++] = idx;
            else rightIndices[ri++] = idx;
        }

        node.featureIndex = chosenFeature;
        node.threshold = chosenThreshold;
        node.left = buildTree(samples, leftIndices, grad, hess, features, depth + 1, maxDepth,
                eta, regLambda, minChildHess, minGain, gainImportance);
        node.right = buildTree(samples, rightIndices, grad, hess, features, depth + 1, maxDepth,
                eta, regLambda, minChildHess, minGain, gainImportance);
        return node;
    }

    public double predictProbability(double[] features) {
        double margin = baseLogOdds;
        for (Node tree : trees) {
            margin += predictTree(tree, features);
        }
        return sigmoid(margin);
    }

    public double[] contributions(double[] features) {
        double[] contrib = new double[FeatureExtractor.FEATURE_COUNT];
        for (Node tree : trees) {
            Node curr = tree;
            while (!curr.isLeaf()) {
                Node next = features[curr.featureIndex] <= curr.threshold ? curr.left : curr.right;
                contrib[curr.featureIndex] += (next.expectedValue - curr.expectedValue);
                curr = next;
            }
        }
        return contrib;
    }

    public double[] featureImportances() {
        return Arrays.copyOf(featureGainImportance, featureGainImportance.length);
    }

    private static double predictTree(Node node, double[] features) {
        Node curr = node;
        while (!curr.isLeaf()) {
            curr = features[curr.featureIndex] <= curr.threshold ? curr.left : curr.right;
        }
        return curr.expectedValue;
    }

    private static double sigmoid(double logit) {
        double clamped = clamp(logit, -20.0, 20.0);
        return 1.0 / (1.0 + Math.exp(-clamped));
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}

