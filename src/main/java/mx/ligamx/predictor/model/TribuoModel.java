package mx.ligamx.predictor.model;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import mx.ligamx.predictor.features.FeatureBuilder;
import mx.ligamx.predictor.features.Preprocessor;
import mx.ligamx.predictor.util.Files2;
import mx.ligamx.predictor.util.Json;
import org.tribuo.Example;
import org.tribuo.Model;
import org.tribuo.Prediction;
import org.tribuo.classification.Label;
import org.tribuo.classification.LabelFactory;
import org.tribuo.impl.ArrayExample;

/** Modelo de Tribuo junto con su preprocesamiento. */
public final class TribuoModel implements OutcomeModel {
    static final List<String> LABELS = List.of("H", "D", "A");

    /**
     * @param base      frecuencias de entrenamiento
     * @param smoothing parte de la predicción que se mezcla con las frecuencias, para evitar probabilidades de 0
     */
    public record Meta(ModelSpec spec, Preprocessor preprocessor, double[] base, double smoothing) {}

    private final Meta meta;
    private final Model<Label> model;

    TribuoModel(Meta meta, Model<Label> model) {
        this.meta = meta;
        this.model = model;
    }

    static Example<Label> example(Map<String, Double> features, Label label) {
        TreeMap<String, Double> sorted = new TreeMap<>(features);
        String[] names = sorted.keySet().toArray(new String[0]);
        double[] values = sorted.values().stream().mapToDouble(Double::doubleValue).toArray();
        return new ArrayExample<>(label, names, values);
    }

    @Override
    public double[] predict(FeatureBuilder.Row row) {
        Prediction<Label> p = model.predict(
                example(meta.preprocessor.transform(row.features()), LabelFactory.UNKNOWN_LABEL));
        double[] out = new double[3];
        double sum = 0;
        for (int k = 0; k < 3; k++) {
            Label l = p.getOutputScores().get(LABELS.get(k));
            out[k] = l == null ? 0 : Math.max(0, l.getScore());
            sum += out[k];
        }
        for (int k = 0; k < 3; k++) {
            double v = sum > 0 ? out[k] / sum : meta.base[k];
            out[k] = (1 - meta.smoothing) * v + meta.smoothing * meta.base[k];
        }
        return out;
    }

    public ModelSpec spec() { return meta.spec; }

    public void save(Path dir, String name) throws IOException {
        Files2.writeAtomic(dir.resolve(name + ".json"), Json.MAPPER.writeValueAsBytes(meta));
        model.serializeToFile(dir.resolve(name + ".tribuo"));
    }

    public static TribuoModel load(Path dir, String name) throws IOException {
        Meta meta = Json.MAPPER.readValue(dir.resolve(name + ".json").toFile(), Meta.class);
        Model<?> raw = Model.deserializeFromFile(dir.resolve(name + ".tribuo"));
        return new TribuoModel(meta, raw.castModel(Label.class));
    }
}
