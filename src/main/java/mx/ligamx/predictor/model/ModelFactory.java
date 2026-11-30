package mx.ligamx.predictor.model;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.features.FeatureBuilder.Row;
import mx.ligamx.predictor.features.Preprocessor;
import mx.ligamx.predictor.model.ModelSpec.Algorithm;
import org.tribuo.Example;
import org.tribuo.MutableDataset;
import org.tribuo.Trainer;
import org.tribuo.classification.Label;
import org.tribuo.classification.LabelFactory;
import org.tribuo.classification.dtree.CARTClassificationTrainer;
import org.tribuo.classification.dtree.impurity.Entropy;
import org.tribuo.classification.ensemble.FullyWeightedVotingCombiner;
import org.tribuo.classification.ensemble.VotingCombiner;
import org.tribuo.classification.mnb.MultinomialNaiveBayesTrainer;
import org.tribuo.classification.sgd.linear.LinearSGDTrainer;
import org.tribuo.classification.sgd.objectives.LogMulticlass;
import org.tribuo.classification.xgboost.XGBoostClassificationTrainer;
import org.tribuo.common.nearest.KNNModel;
import org.tribuo.common.nearest.KNNTrainer;
import org.tribuo.common.tree.RandomForestTrainer;
import org.tribuo.math.distance.L2Distance;
import org.tribuo.math.neighbour.NeighboursQueryFactoryType;
import org.tribuo.math.optimisers.AdaGrad;
import org.tribuo.provenance.SimpleDataSourceProvenance;

/** Entrena cualquier modelo. Solo usa filas anteriores a {@code asOf} y no aptas para inicialización. */
public final class ModelFactory {
    public static final long SEED = 20261130L;
    private static final int MIN_ROWS = 200;

    private ModelFactory() {}

    public static OutcomeModel train(ModelSpec spec, List<Row> rows, LocalDate asOf) {
        // Dixon-Coles ya se ajustó para cada fecha con datos anteriores.
        if (spec.algorithm() == Algorithm.DIXON_COLES) return row -> row.matrix().outcome();

        LocalDate start = spec.historyStart(asOf);
        List<Row> train = rows.stream()
                .filter(r -> r.match().date().isBefore(asOf) && !r.match().date().isBefore(start))
                .filter(r -> r.match().confidence() != Match.Confidence.WARMUP).toList();
        if (train.size() < MIN_ROWS) throw new IllegalArgumentException("Muy pocos partidos: " + train.size());
        double[] weights = train.stream().mapToDouble(r -> spec.halfLife() == 0 ? 1
                : Math.pow(0.5, ChronoUnit.DAYS.between(r.match().date(), asOf) / (365.25 * spec.halfLife()))).toArray();
        double[] base = new double[3];
        double total = 0;
        for (int i = 0; i < weights.length; i++) {
            base[train.get(i).match().outcome()] += weights[i];
            total += weights[i];
        }
        for (int k = 0; k < 3; k++) base[k] /= total;
        if (spec.algorithm() == Algorithm.FREQUENCY) return row -> base.clone();

        boolean bins = spec.algorithm() == Algorithm.NAIVE_BAYES;
        List<String> names = ModelSpec.select(spec.features(), train.get(0).features().keySet());
        Preprocessor pre = Preprocessor.fit(train.stream().map(Row::features).toList(), names, bins);
        LabelFactory factory = new LabelFactory();
        MutableDataset<Label> data = new MutableDataset<>(new SimpleDataSourceProvenance("ligamx", factory), factory);
        // La media de los pesos es 1 para que los hiperparámetros signifiquen lo mismo con y sin pesos.
        double scale = weights.length / total;
        for (int i = 0; i < train.size(); i++) {
            Row r = train.get(i);
            Example<Label> ex = TribuoModel.example(pre.transform(r.features()),
                    new Label(TribuoModel.LABELS.get(r.match().outcome())));
            ex.setWeight((float) (weights[i] * scale));
            data.add(ex);
        }
        double smoothing = switch (spec.algorithm()) {
            case KNN, RANDOM_FOREST -> 0.05;
            default -> 0.01;
        };
        return new TribuoModel(new TribuoModel.Meta(spec, pre, base, smoothing), trainer(spec).train(data));
    }

    private static Trainer<Label> trainer(ModelSpec s) {
        return switch (s.algorithm()) {
            case NAIVE_BAYES -> new MultinomialNaiveBayesTrainer(s.p1());
            case ELO, LOGISTIC -> new LinearSGDTrainer(new LogMulticlass(), new AdaGrad(s.p1(), 0.1),
                    (int) s.p2(), Integer.MAX_VALUE, 16, SEED);
            case KNN -> new KNNTrainer<>((int) s.p1(), new L2Distance(), 1, new VotingCombiner(),
                    KNNModel.Backend.THREADPOOL, NeighboursQueryFactoryType.BRUTE_FORCE);
            case RANDOM_FOREST -> new RandomForestTrainer<>(new CARTClassificationTrainer((int) s.p1(),
                    (float) s.p2(), 0f, 0.3f, false, new Entropy(), SEED), new FullyWeightedVotingCombiner(), 200, SEED);
            // Un solo hilo para que el resultado sea reproducible.
            case XGBOOST -> new XGBoostClassificationTrainer((int) s.p2(), 0.04, 0, (int) s.p1(), 10, 0.7, 0.5,
                    5, 0, 1, true, SEED);
            default -> throw new IllegalArgumentException(s.algorithm().name());
        };
    }
}
