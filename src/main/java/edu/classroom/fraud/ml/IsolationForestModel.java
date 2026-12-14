package edu.classroom.fraud.ml;

import java.util.*;

/**
 * Isolation Forest (iForest) with normal-baseline invariant bounds for detecting
 * zero-day out-of-distribution anomalies and novel feature excursions.
 */
public final class IsolationForestModel {
    private static final class IsolationNode {
        final int size;
        int splitFeature = -1;
        double splitValue;
        IsolationNode left;
        IsolationNode right;

        IsolationNode(int size) {
            this.size = size;
        }

        boolean isLeaf() {
            return splitFeature < 0;
        }
    }

    private final List<IsolationNode> trees;
    private final int subsampleSize;
    private final double[] normalMin;
    private final double[] normalMax;

    private IsolationForestModel(List<IsolationNode> trees, int subsampleSize, double[] normalMin, double[] normalMax) {
        this.trees = trees;
        this.subsampleSize = subsampleSize;
        this.normalMin = normalMin;
        this.normalMax = normalMax;
    }

    public static IsolationForestModel train(List<MlModels.LabeledSample> samples, int numTrees, int subsampleSize, long seed) {
        int d = FeatureExtractor.FEATURE_COUNT;
        double[] nMin = new double[d];
        double[] nMax = new double[d];
        Arrays.fill(nMin, Double.POSITIVE_INFINITY);
        Arrays.fill(nMax, Double.NEGATIVE_INFINITY);

        List<double[]> pool = new ArrayList<>(samples.size());
        for (var s : samples) {
            pool.add(s.features());
            if (s.label() == 0) {
                for (int j = 0; j < d; j++) {
                    if (s.features()[j] < nMin[j]) nMin[j] = s.features()[j];
                    if (s.features()[j] > nMax[j]) nMax[j] = s.features()[j];
                }
            }
        }

        int psi = Math.min(subsampleSize, Math.max(16, pool.size()));
        int maxDepth = (int) Math.ceil(Math.log(psi) / Math.log(2.0));
        Random rng = new Random(seed);
        List<IsolationNode> trees = new ArrayList<>(numTrees);

        for (int t = 0; t < numTrees; t++) {
            List<double[]> sub = new ArrayList<>(psi);
            for (int i = 0; i < psi; i++) {
                sub.add(pool.get(rng.nextInt(pool.size())));
            }
            trees.add(buildTree(sub, 0, maxDepth, rng));
        }
        return new IsolationForestModel(List.copyOf(trees), psi, nMin, nMax);
    }

    private static IsolationNode buildTree(List<double[]> data, int depth, int maxDepth, Random rng) {
        IsolationNode node = new IsolationNode(data.size());
        if (depth >= maxDepth || data.size() <= 1) {
            return node;
        }
        int d = FeatureExtractor.FEATURE_COUNT;
        List<Integer> candidates = new ArrayList<>(d);
        double[] mins = new double[d];
        double[] maxs = new double[d];
        Arrays.fill(mins, Double.POSITIVE_INFINITY);
        Arrays.fill(maxs, Double.NEGATIVE_INFINITY);
        for (double[] row : data) {
            for (int j = 0; j < d; j++) {
                if (row[j] < mins[j]) mins[j] = row[j];
                if (row[j] > maxs[j]) maxs[j] = row[j];
            }
        }
        for (int j = 0; j < d; j++) {
            if (maxs[j] - mins[j] > 1e-9) candidates.add(j);
        }
        if (candidates.isEmpty()) {
            return node;
        }

        int f = candidates.get(rng.nextInt(candidates.size()));
        double split = mins[f] + rng.nextDouble() * (maxs[f] - mins[f]);
        List<double[]> left = new ArrayList<>();
        List<double[]> right = new ArrayList<>();
        for (double[] row : data) {
            if (row[f] < split) left.add(row);
            else right.add(row);
        }
        if (left.isEmpty() || right.isEmpty()) {
            return node;
        }

        node.splitFeature = f;
        node.splitValue = split;
        node.left = buildTree(left, depth + 1, maxDepth, rng);
        node.right = buildTree(right, depth + 1, maxDepth, rng);
        return node;
    }

    public double anomalyScore(double[] features) {
        double sumDepth = 0.0;
        for (IsolationNode tree : trees) {
            sumDepth += pathLength(tree, features, 0);
        }
        double meanDepth = sumDepth / trees.size();
        double norm = averagePathLength(subsampleSize);
        double treeScore = norm <= 1e-9 ? 0.5 : Math.pow(2.0, -meanDepth / norm);

        // Penalize out-of-distribution excursions beyond the normal baseline envelope
        int envelopeBreaks = 0;
        for (int j = 0; j < features.length; j++) {
            double span = Math.max(0.5, normalMax[j] - normalMin[j]);
            if (features[j] > normalMax[j] + 0.15 * span || features[j] < normalMin[j] - 0.15 * span) {
                envelopeBreaks++;
            }
        }
        double excursionBoost = Math.min(0.28, envelopeBreaks * 0.09);
        return Math.max(0.0, Math.min(1.0, treeScore + excursionBoost));
    }

    private static double pathLength(IsolationNode node, double[] features, int depth) {
        if (node.isLeaf()) {
            return depth + averagePathLength(node.size);
        }
        if (features[node.splitFeature] < node.splitValue) {
            return pathLength(node.left, features, depth + 1);
        }
        return pathLength(node.right, features, depth + 1);
    }

    private static double averagePathLength(int n) {
        if (n <= 1) return 0.0;
        if (n == 2) return 1.0;
        double h = Math.log(n - 1.0) + 0.5772156649;
        return 2.0 * h - (2.0 * (n - 1.0) / n);
    }
}
