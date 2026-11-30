package mx.ligamx.predictor.picks;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.util.Files2;
import mx.ligamx.predictor.util.Json;

/**
 * Historial de solo escritura al final. Cada registro incluye la huella del anterior, así que
 * cualquier cambio o eliminación posterior se detecta al leerlo.
 */
public class PickLedger {
    public enum Kind {
        /** Probabilidades 1X2 del modelo sin cuotas, para vigilar su rendimiento. */
        PREDICTION,
        /** Sugerencia principal ("Más predecibles"). */
        PREDICTABLE,
        /** Diferencia con el mercado. */
        VALUE
    }

    public enum Type { PUBLISHED, WITHDRAWN, SETTLED }

    /**
     * @param probabilities solo en PREDICTION
     * @param odds          cuota promedio al publicarse; null si no hay
     * @param won           solo en SETTLED; null en PREDICTION
     */
    public record Entry(Type type, Kind kind, String matchKey, Instant createdAt, Instant kickoff, LocalDate date,
                        String home, String away, Market market, Double probability, double[] probabilities,
                        Double baseRate, Double odds, String modelVersion, Integer homeGoals, Integer awayGoals,
                        Boolean won, String previousHash, String hash) {
        Entry withHash(String h) {
            return new Entry(type, kind, matchKey, createdAt, kickoff, date, home, away, market, probability,
                    probabilities, baseRate, odds, modelVersion, homeGoals, awayGoals, won, previousHash, h);
        }
    }

    /** Última versión antes del inicio y, si ya se jugó, su resultado. */
    public record Final(Entry published, Entry settled) {}

    private static final String GENESIS = "0".repeat(64);
    private static final ObjectWriter LINE = Json.MAPPER.writer()
            .without(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);

    private final Path file;
    private final Clock clock;
    private final List<Entry> entries = new ArrayList<>();

    public PickLedger(Path file, Clock clock) throws IOException {
        this.file = file;
        this.clock = clock;
        if (!Files.exists(file)) return;
        String prev = GENESIS;
        int n = 0;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank()) continue;
            n++;
            Entry e = Json.MAPPER.readValue(line, Entry.class);
            if (!prev.equals(e.previousHash()) || !hash(e).equals(e.hash())) {
                throw new IOException("El historial de sugerencias fue modificado (registro " + n + ")");
            }
            entries.add(e);
            prev = e.hash();
        }
    }

    public synchronized List<Entry> entries() { return List.copyOf(entries); }

    /** Publica o actualiza. Devuelve false si el partido ya empezó o si no hubo cambios importantes. */
    public synchronized boolean publish(Kind kind, String key, Instant kickoff, LocalDate date, String home,
                                        String away, Market market, Double probability, double[] probabilities,
                                        Double baseRate, Double odds, String model) throws IOException {
        Instant now = clock.instant();
        if (kickoff == null || !now.isBefore(kickoff)) return false;
        Entry last = last(kind, key);
        if (last != null && last.type() == Type.SETTLED) return false;
        if (last != null && last.type() == Type.PUBLISHED && last.market() == market
                && last.kickoff().equals(kickoff) && model.equals(last.modelVersion())
                && close(last.probability(), probability, 0.005) && close(last.odds(), odds, 0.02)
                && sameProbabilities(last.probabilities(), probabilities)) {
            return false;
        }
        append(new Entry(Type.PUBLISHED, kind, key, now, kickoff, date, home, away, market, probability,
                probabilities, baseRate, odds, model, null, null, null, lastHash(), null));
        return true;
    }

    /** Retira una sugerencia vigente antes del inicio. */
    public synchronized boolean withdraw(Kind kind, String key) throws IOException {
        Entry last = last(kind, key);
        Instant now = clock.instant();
        if (last == null || last.type() != Type.PUBLISHED || !now.isBefore(last.kickoff())) return false;
        append(new Entry(Type.WITHDRAWN, kind, key, now, last.kickoff(), last.date(), last.home(), last.away(), null,
                null, null, null, null, last.modelVersion(), null, null, null, lastHash(), null));
        return true;
    }

    /** Cierra con partidos aceptados (marcador a 90'). Los marcadores provisionales no llegan aquí. */
    public synchronized int settle(List<Match> accepted) throws IOException {
        int n = 0;
        for (Final f : finals().values()) {
            Entry p = f.published();
            if (f.settled() != null || p.type() != Type.PUBLISHED || clock.instant().isBefore(p.kickoff())) continue;
            Match m = accepted.stream().filter(x -> key(x).equals(p.matchKey()))
                    .filter(x -> Math.abs(x.date().toEpochDay() - p.date().toEpochDay()) <= 1).findFirst().orElse(null);
            if (m == null) continue;
            Boolean won = p.kind() == Kind.PREDICTION ? null : (Boolean) p.market().won(m);
            append(new Entry(Type.SETTLED, p.kind(), p.matchKey(), clock.instant(), p.kickoff(), p.date(), p.home(),
                    p.away(), p.market(), p.probability(), p.probabilities(), p.baseRate(), p.odds(),
                    p.modelVersion(), m.homeGoals(), m.awayGoals(), won, lastHash(), null));
            n++;
        }
        return n;
    }

    public static String key(Match m) {
        return m.tournament() + "|" + m.stage() + "|" + m.home() + "|" + m.away();
    }

    /** Por partido y tipo: el último registro previo al inicio (incluidas las retiradas) y su cierre. */
    public synchronized Map<String, Final> finals() {
        Map<String, Final> out = new LinkedHashMap<>();
        for (Entry e : entries) {
            String id = e.kind() + "|" + e.matchKey();
            Final old = out.get(id);
            out.put(id, e.type() == Type.SETTLED ? new Final(old == null ? e : old.published(), e) : new Final(e, null));
        }
        return out;
    }

    private Entry last(Kind kind, String key) {
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).kind() == kind && entries.get(i).matchKey().equals(key)) return entries.get(i);
        }
        return null;
    }

    private String lastHash() { return entries.isEmpty() ? GENESIS : entries.get(entries.size() - 1).hash(); }

    private void append(Entry e) throws IOException {
        Entry signed = e.withHash(hash(e));
        Files.createDirectories(file.getParent());
        Files.writeString(file, LINE.writeValueAsString(signed) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        entries.add(signed);
    }

    private static String hash(Entry e) throws JsonProcessingException {
        return Files2.sha256(LINE.writeValueAsBytes(e.withHash(null)));
    }

    private static boolean close(Double a, Double b, double tolerance) {
        return a == null || b == null ? a == b : Math.abs(a - b) <= tolerance;
    }

    private static boolean sameProbabilities(double[] a, double[] b) {
        if (a == null || b == null) return a == b;
        for (int i = 0; i < a.length; i++) if (Math.abs(a[i] - b[i]) > 0.005) return false;
        return Arrays.stream(a).allMatch(Double::isFinite);
    }
}
