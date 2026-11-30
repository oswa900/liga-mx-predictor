package mx.ligamx.predictor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.tribuo.Model;
import org.tribuo.MutableDataset;
import org.tribuo.Prediction;
import org.tribuo.Trainer;
import org.tribuo.classification.Label;
import org.tribuo.classification.LabelFactory;
import org.tribuo.classification.dtree.CARTClassificationTrainer;
import org.tribuo.classification.dtree.impurity.Entropy;
import org.tribuo.classification.ensemble.AdaBoostTrainer;
import org.tribuo.classification.ensemble.VotingCombiner;
import org.tribuo.classification.mnb.MultinomialNaiveBayesTrainer;
import org.tribuo.classification.sgd.linear.LinearSGDTrainer;
import org.tribuo.classification.sgd.objectives.LogMulticlass;
import org.tribuo.classification.xgboost.XGBoostClassificationTrainer;
import org.tribuo.common.nearest.KNNModel;
import org.tribuo.common.nearest.KNNTrainer;
import org.tribuo.common.tree.RandomForestTrainer;
import org.tribuo.impl.ArrayExample;
import org.tribuo.math.distance.L2Distance;
import org.tribuo.math.neighbour.NeighboursQueryFactoryType;
import org.tribuo.math.optimisers.AdaGrad;
import org.tribuo.provenance.SimpleDataSourceProvenance;

/** Comprueba que cada algoritmo (incluido el código nativo de XGBoost) funcione en esta máquina y ruta. */
class TribuoSmokeTest {
    private static final String[] NAMES = {"a", "b", "c"};

    private static MutableDataset<Label> data() {
        LabelFactory factory = new LabelFactory();
        MutableDataset<Label> ds = new MutableDataset<>(new SimpleDataSourceProvenance("smoke", factory), factory);
        Random rnd = new Random(7);
        String[] labels = {"H", "D", "A"};
        for (int i = 0; i < 300; i++) {
            int k = i % 3;
            double[] x = new double[3];
            for (int j = 0; j < 3; j++) {
                x[j] = Math.max(0.01, (j == k ? 2.0 : 0.5) + 0.3 * rnd.nextGaussian());
            }
            ArrayExample<Label> ex = new ArrayExample<>(new Label(labels[k]), NAMES, x);
            ex.setWeight(i < 150 ? 0.5f : 1f);
            ds.add(ex);
        }
        return ds;
    }

    @TestFactory
    Iterable<DynamicTest> everyAlgorithmTrainsAndPredicts() {
        Map<String, Trainer<Label>> trainers = new LinkedHashMap<>();
        trainers.put("naiveBayes", new MultinomialNaiveBayesTrainer(1.0));
        trainers.put("logistica", new LinearSGDTrainer(new LogMulticlass(), new AdaGrad(0.1, 0.1), 10, 1L));
        trainers.put("knn", new KNNTrainer<>(15, new L2Distance(), 1, new VotingCombiner(),
                KNNModel.Backend.THREADPOOL, NeighboursQueryFactoryType.KD_TREE));
        trainers.put("randomForest", new RandomForestTrainer<>(
                new CARTClassificationTrainer(5, 5f, 0f, 0.6f, false, new Entropy(), 1L), new VotingCombiner(), 25, 1L));
        trainers.put("xgboost", new XGBoostClassificationTrainer(20, 0.1, 0, 3, 1, 1, 1, 1, 0, 1, true, 1L));
        trainers.put("adaBoost", new AdaBoostTrainer(new CARTClassificationTrainer(2), 10, 1L));

        return trainers.entrySet().stream().map(e -> DynamicTest.dynamicTest(e.getKey(), () -> {
            Model<Label> model = e.getValue().train(data());
            Prediction<Label> p = model.predict(
                    new ArrayExample<>(LabelFactory.UNKNOWN_LABEL, NAMES, new double[] {2.0, 0.5, 0.5}));
            assertEquals("H", p.getOutput().getLabel());
            assertEquals(3, p.getOutputScores().size());
            System.out.println("[smoke] " + e.getKey() + " probabilistico=" + p.hasProbabilities()
                    + " " + p.getOutputScores());
            assertTrue(p.getOutputScores().values().stream().allMatch(l -> Double.isFinite(l.getScore())));
        })).toList();
    }
}
