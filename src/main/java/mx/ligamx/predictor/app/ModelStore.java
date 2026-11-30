package mx.ligamx.predictor.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.evaluation.BlockBootstrap;
import mx.ligamx.predictor.evaluation.FinalTest;
import mx.ligamx.predictor.evaluation.Selection;
import mx.ligamx.predictor.evaluation.Validator;
import mx.ligamx.predictor.features.FeatureBuilder;
import mx.ligamx.predictor.features.FeatureBuilder.Row;
import mx.ligamx.predictor.model.ModelFactory;
import mx.ligamx.predictor.model.ModelSpec;
import mx.ligamx.predictor.model.ModelSpec.Algorithm;
import mx.ligamx.predictor.model.OutcomeModel;
import mx.ligamx.predictor.model.TribuoModel;
import mx.ligamx.predictor.picks.Market;
import mx.ligamx.predictor.picks.PickRules;
import mx.ligamx.predictor.util.Files2;
import mx.ligamx.predictor.util.Json;

/** Guarda los modelos por versión. El modelo activo solo cambia si el nuevo pasa todos los controles. */
public class ModelStore {
    /**
     * @param trainingSha huella de los partidos usados: si uno cambia, hay que reentrenar
     * @param advantageProven todo el intervalo frente a la frecuencia histórica es favorable
     * @param marketBetter    todo el intervalo frente al mercado es desfavorable
     * @param rules       reglas de sugerencias después de la prueba final
     */
    public record Meta(String version, Instant trainedAt, LocalDate dataEnd, int matches, String trainingSha,
                       List<String> featureNames, double[] frequency, Selection selection,
                       Map<Market.Family, PickRules.FamilyRule> rules, boolean valueProven, boolean beatsFrequency,
                       boolean advantageProven, boolean marketBetter) {}

    public record Bundle(Meta meta, Map<Algorithm, OutcomeModel> models) {}

    private record Pointer(String version, String previous) {}

    private final Path dir;

    public ModelStore(Path dir) { this.dir = dir; }

    public Bundle train(List<Match> matches, Selection sel, FinalTest.Result test) throws IOException {
        LocalDate end = matches.stream().map(Match::date).max(LocalDate::compareTo).orElseThrow();
        LocalDate asOf = end.plusDays(1);
        List<Row> rows = new FeatureBuilder(sel.dixonColes()).build(matches, Validator.FEATURES_FROM);
        Map<Algorithm, OutcomeModel> models = new EnumMap<>(Algorithm.class);
        for (ModelSpec s : sel.members()) models.put(s.algorithm(), ModelFactory.train(s, rows, asOf));
        Row sample = rows.get(rows.size() - 1);
        String version = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(Instant.now());
        Meta meta = new Meta(version, Instant.now(), end, matches.size(), trainingSha(matches, end),
                List.copyOf(sample.features().keySet()), models.get(Algorithm.FREQUENCY).predict(sample), sel,
                test.rules(), test.valueProven(), test.beatsFrequency(),
                difference(test, "Frecuencia histórica").high() < 0,
                difference(test, "Mercado (modelo sin cuotas)").low() > 0);

        Path target = dir.resolve(version);
        for (var e : models.entrySet()) {
            if (e.getValue() instanceof TribuoModel t) {
                Files.createDirectories(target);
                t.save(target, e.getKey().name());
            }
        }
        Files2.writeAtomic(target.resolve("metadata.json"), Json.MAPPER.writeValueAsBytes(meta));

        // Antes de activarlo: se vuelve a cargar del disco y debe dar las mismas predicciones válidas.
        Bundle loaded = load(version);
        List<Row> checks = rows.subList(Math.max(0, rows.size() - 50), rows.size());
        for (var e : models.entrySet()) {
            for (Row r : checks) verify(e.getKey(), e.getValue().predict(r), loaded.models().get(e.getKey()).predict(r));
        }
        Pointer old = pointer();
        Files2.writeAtomic(dir.resolve("current.json"),
                Json.MAPPER.writeValueAsBytes(new Pointer(version, old == null ? null : old.version())));
        return loaded;
    }

    private static BlockBootstrap.Interval difference(FinalTest.Result test, String reference) {
        return test.comparisons().stream().filter(c -> c.reference().equals(reference)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Falta la comparación con " + reference)).difference();
    }

    static void verify(Algorithm a, double[] expected, double[] actual) throws IOException {
        double sum = 0;
        for (int c = 0; c < 3; c++) {
            if (!(actual[c] > 0) || Math.abs(expected[c] - actual[c]) > 1e-6) {
                throw new IOException("El modelo nuevo no pasó los controles: " + a);
            }
            sum += actual[c];
        }
        if (Math.abs(sum - 1) > 1e-6) throw new IOException("Las probabilidades no suman 1: " + a);
    }

    /** Vuelve a la versión anterior. */
    public String rollback() throws IOException {
        Pointer p = pointer();
        if (p == null || p.previous() == null) throw new IOException("No hay una versión anterior");
        load(p.previous());
        Files2.writeAtomic(dir.resolve("current.json"),
                Json.MAPPER.writeValueAsBytes(new Pointer(p.previous(), p.version())));
        return p.previous();
    }

    /** Devuelve null si todavía no hay un modelo. */
    public Bundle current() throws IOException {
        Pointer p = pointer();
        return p == null ? null : load(p.version());
    }

    public String currentVersion() throws IOException {
        Pointer p = pointer();
        return p == null ? null : p.version();
    }

    private Pointer pointer() throws IOException {
        Path f = dir.resolve("current.json");
        return Files.exists(f) ? Json.MAPPER.readValue(f.toFile(), Pointer.class) : null;
    }

    private Bundle load(String version) throws IOException {
        Path d = dir.resolve(version);
        Meta meta = Json.MAPPER.readValue(d.resolve("metadata.json").toFile(), Meta.class);
        Map<Algorithm, OutcomeModel> models = new EnumMap<>(Algorithm.class);
        for (ModelSpec s : meta.selection().members()) {
            models.put(s.algorithm(), switch (s.algorithm()) {
                case FREQUENCY -> row -> meta.frequency().clone();
                case DIXON_COLES -> row -> row.matrix().outcome();
                default -> TribuoModel.load(d, s.algorithm().name());
            });
        }
        return new Bundle(meta, models);
    }

    public static String trainingSha(List<Match> matches, LocalDate end) {
        List<String> lines = new ArrayList<>();
        for (Match m : matches) {
            if (!m.date().isAfter(end)) {
                lines.add(m.id() + " " + m.homeGoals() + "-" + m.awayGoals() + " " + m.stage() + " " + m.leg());
            }
        }
        lines.sort(null);
        return Files2.sha256(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
    }
}
