package mx.ligamx.predictor.clean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.RawMatch;
import mx.ligamx.predictor.domain.Source;
import mx.ligamx.predictor.ingest.FootballDataClient;
import mx.ligamx.predictor.ingest.FootballDataParser;
import mx.ligamx.predictor.ingest.FootballTxtParser;
import mx.ligamx.predictor.ingest.OpenFootballClient;
import mx.ligamx.predictor.ingest.RawStore;
import mx.ligamx.predictor.ingest.WikipediaClient;
import mx.ligamx.predictor.ingest.WikipediaParser;
import mx.ligamx.predictor.util.Files2;
import mx.ligamx.predictor.util.Json;
import mx.ligamx.predictor.util.Paths2;

/** Lee los originales, cruza las fuentes y escribe los CSV procesados y el informe de calidad. */
public class CleanPipeline {
    public record Output(QualityGate.Report report, MatchReconciler.Result result, List<RawMatch> raw) {}

    private final Paths2 paths;

    public CleanPipeline(Paths2 paths) { this.paths = paths; }

    private record Parsed(FootballDataParser.Result a, List<RawMatch> raw, TeamResolver teams) {}

    /** Lee todas las fuentes sin cambiar los datos procesados. */
    public List<RawMatch> readRaw(List<RawMatch> extra) throws IOException { return parse(extra).raw(); }

    private Parsed parse(List<RawMatch> extra) throws IOException {
        RawStore store = new RawStore(paths.raw());
        TeamResolver teams = new TeamResolver(paths.config());
        FootballDataParser.Result a = new FootballDataParser(teams).parseResults(store.read(FootballDataClient.RESULTS));
        List<RawMatch> raw = new ArrayList<>(a.matches());
        FootballTxtParser txt = new FootballTxtParser(teams);
        for (String n : store.names(OpenFootballClient.PREFIX)) {
            int year = Integer.parseInt(Path.of(n).getFileName().toString().substring(0, 4));
            raw.addAll(txt.parse(store.read(n), year));
        }
        WikipediaParser wiki = new WikipediaParser(teams);
        for (String n : store.names(WikipediaClient.PREFIX)) {
            String key = Path.of(n).getFileName().toString().replace(".wiki", "");
            raw.addAll(wiki.parse(store.read(n), key));
        }
        raw.addAll(extra);
        return new Parsed(a, raw, teams);
    }

    /**
     * @param extra marcadores recientes de C (puede estar vacío)
     */
    public Output run(List<RawMatch> extra) throws IOException {
        Parsed parsed = parse(extra);
        FootballDataParser.Result a = parsed.a();
        List<RawMatch> raw = parsed.raw();
        TeamResolver teams = parsed.teams();
        MatchReconciler.Result r = new MatchReconciler(teams).reconcile(raw);

        Map<String, Integer> aByTournament = new TreeMap<>();
        for (RawMatch m : a.matches()) aByTournament.merge(m.tournament(), 1, Integer::sum);
        Map<String, Integer> acceptedInA = acceptedInA(a.matches(), r);
        QualityGate.Report report = QualityGate.check(aByTournament, a.bad().size(), r, acceptedInA,
                teams.unknownNames());
        write(r, a.bad(), report);
        return new Output(report, r, raw);
    }

    /**
     * Filas de A cuyo partido fue aceptado. Se calcula de forma independiente del número de rechazados,
     * para que la comprobación "aceptados + rechazados = total" pueda detectar errores.
     */
    private static Map<String, Integer> acceptedInA(List<RawMatch> a, MatchReconciler.Result r) {
        Map<String, List<Match>> byPair = new TreeMap<>();
        for (Match m : r.accepted()) {
            byPair.computeIfAbsent(m.tournament() + "|" + m.home() + "|" + m.away(), k -> new ArrayList<>()).add(m);
        }
        Map<String, Integer> out = new TreeMap<>();
        List<RawMatch> sorted = new ArrayList<>(a);
        sorted.sort(Comparator.comparing(RawMatch::kickoff));
        for (RawMatch x : sorted) {
            List<Match> options = byPair.getOrDefault(x.tournament() + "|" + x.home() + "|" + x.away(), List.of());
            Match hit = options.stream()
                    .filter(m -> Math.abs(m.date().toEpochDay() - x.date().toEpochDay()) <= 10)
                    .min(Comparator.comparingLong(m -> Math.abs(m.date().toEpochDay() - x.date().toEpochDay())))
                    .orElse(null);
            if (hit != null) {
                options.remove(hit);
                out.merge(x.tournament(), 1, Integer::sum);
            }
        }
        return out;
    }

    private void write(MatchReconciler.Result r, List<FootballDataParser.BadRow> bad, QualityGate.Report report)
            throws IOException {
        Path p = paths.processed();
        // Si el control falla, se conservan los últimos datos válidos y el resultado queda aparte para revisarlo.
        MatchCsv.write(p.resolve(report.passed() ? "matches.csv" : "matches.failed.csv"), r.accepted());
        List<Object[]> rej = new ArrayList<>();
        r.rejected().stream()
                .sorted(Comparator.comparing(MatchReconciler.Rejected::date).thenComparing(MatchReconciler.Rejected::home))
                .forEach(x -> rej.add(new Object[] {x.tournament(), x.date(), x.home(), x.away(), x.reason(),
                    x.inA() ? "si" : "no", x.detail()}));
        for (var b : bad) rej.add(new Object[] {"", "", "", "", b.reason(), "si", b.text()});
        MatchCsv.writeRows(p.resolve("rejected_matches.csv"),
                new String[] {"tournament", "date", "home", "away", "reason", "in_a", "detail"}, rej);
        List<Object[]> con = new ArrayList<>();
        r.conflicts().stream().sorted(Comparator.comparing(MatchReconciler.Conflict::date))
                .forEach(x -> con.add(new Object[] {x.tournament(), x.date(), x.home(), x.away(), x.accepted(), x.detail()}));
        MatchCsv.writeRows(p.resolve("conflicts.csv"),
                new String[] {"tournament", "date", "home", "away", "accepted", "detail"}, con);
        Files.createDirectories(paths.reports());
        Files2.writeAtomic(paths.reports().resolve("data_quality.json"), Json.MAPPER.writeValueAsBytes(report));
    }

    /** Cuántos registros leyó cada fuente, por estado. */
    public static Map<String, Integer> rawCounts(List<RawMatch> raw) {
        Map<String, Integer> m = new TreeMap<>();
        for (RawMatch r : raw) m.merge(r.source() + " " + r.status() + (r.hasScore() ? "" : " sin marcador"), 1, Integer::sum);
        for (Source s : Source.values()) m.putIfAbsent(s + " PLAYED", 0);
        return m;
    }
}
