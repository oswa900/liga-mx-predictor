package mx.ligamx.predictor.app;

import com.fasterxml.jackson.core.type.TypeReference;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import mx.ligamx.predictor.automation.ProcessLock;
import mx.ligamx.predictor.automation.RetrainPolicy;
import mx.ligamx.predictor.automation.SpendPolicy;
import mx.ligamx.predictor.clean.CleanPipeline;
import mx.ligamx.predictor.clean.KickoffNormalizer;
import mx.ligamx.predictor.clean.MatchCsv;
import mx.ligamx.predictor.clean.TeamResolver;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.MatchContext;
import mx.ligamx.predictor.domain.Odds;
import mx.ligamx.predictor.domain.RawMatch;
import mx.ligamx.predictor.domain.Source;
import mx.ligamx.predictor.evaluation.FinalTest;
import mx.ligamx.predictor.evaluation.Metrics;
import mx.ligamx.predictor.evaluation.Selection;
import mx.ligamx.predictor.ingest.Downloader;
import mx.ligamx.predictor.ingest.FootballDataClient;
import mx.ligamx.predictor.ingest.FootballDataParser;
import mx.ligamx.predictor.ingest.RawStore;
import mx.ligamx.predictor.live.CreditBudget;
import mx.ligamx.predictor.live.LiveData;
import mx.ligamx.predictor.live.LiveData.Event;
import mx.ligamx.predictor.live.LiveData.EventOdds;
import mx.ligamx.predictor.live.LiveStore;
import mx.ligamx.predictor.live.OddsApiClient;
import mx.ligamx.predictor.live.Schedule;
import mx.ligamx.predictor.live.Schedule.TimeStatus;
import mx.ligamx.predictor.live.Schedule.Upcoming;
import mx.ligamx.predictor.picks.Market;
import mx.ligamx.predictor.picks.PickLedger;
import mx.ligamx.predictor.picks.PickLedger.Kind;
import mx.ligamx.predictor.picks.PickRules;
import mx.ligamx.predictor.util.Files2;
import mx.ligamx.predictor.util.HttpFetcher;
import mx.ligamx.predictor.util.Json;
import mx.ligamx.predictor.util.Paths2;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reúne datos, modelos, partidos en vivo e historial. La usan la consola, la web y la tarea de Windows. */
public class AppService {
    private static final Logger LOG = LoggerFactory.getLogger(AppService.class);
    /** Más tiempo sin revisar las fuentes impide dar sugerencias. */
    private static final Duration MAX_DATA_AGE = Duration.ofHours(36);
    /** Más tiempo sin respuesta de C hace que se use el respaldo D. */
    private static final Duration MAX_EVENTS_AGE = Duration.ofHours(3);
    private static final Duration EVENTS_EVERY = Duration.ofMinutes(29);
    private static final int PENDING_DAYS = 30;
    private static final int DRIFT_MATCHES = 50;
    private static final int UPCOMING_DAYS = 14;

    /** Resultado de la última actualización. {@code lastOk}: última descarga correcta por fuente. */
    public record UpdateStatus(Instant finishedAt, Map<String, Downloader.Status> sources, Map<String, Instant> lastOk,
                               boolean qualityPassed, List<String> problems, String retrain, int settled,
                               String error) {}

    /** Valor en una línea de goles; nunca se considera demostrado. */
    public record TotalValue(String label, double probability, double averageOdds, double expectedValue,
                             String bestBookmaker, double bestOdds) {}

    /**
     * @param prediction null si no se puede predecir; {@code error} explica por qué
     * @param bestBookmaker casa con la mejor cuota para {@code prediction.value}
     */
    public record MatchView(Upcoming match, String homeName, String awayName, PredictionService.Result prediction,
                            EventOdds odds, boolean oddsFresh, String bestBookmaker, Double bestOdds,
                            List<TotalValue> totalValues, String error, LeagueView.Context context) {}

    public record PlayedView(LocalDate date, String homeName, String awayName, int homeGoals, int awayGoals,
                             boolean provisional) {}

    public record TodayView(Instant now, LocalDate today, boolean live, String liveNote, List<String> paused,
                            List<MatchView> matches, List<PlayedView> played, List<MatchView> upcoming,
                            List<LeagueView.Result> recent) {}

    /** Estadísticas del historial real. {@code expected} = probabilidad media que se había publicado. */
    public record LedgerStats(Kind kind, int settled, int hits, Double expected, int withOdds, Double roi) {}

    public record LedgerView(List<LedgerStats> stats, List<PickLedger.Final> entries, Map<String, String> names) {}

    private record Loaded(List<Match> matches, List<RawMatch> raw, PredictionService predictions, String version) {}

    private final Paths2 paths;
    private final Clock clock;
    private final HttpFetcher http;
    private final TeamResolver teams;
    private final LiveStore live;
    private final CreditBudget budget;
    private final OddsApiClient api;
    private volatile Loaded loaded;

    public AppService(Paths2 paths, Clock clock, HttpFetcher http) throws IOException {
        this.paths = paths;
        this.clock = clock;
        this.http = http;
        this.teams = new TeamResolver(paths.config());
        this.live = new LiveStore(paths.live());
        this.budget = new CreditBudget(paths.live().resolve("credits.json"), clock);
        this.api = SecretConfig.oddsApiKey(paths.config())
                .map(k -> new OddsApiClient(http, k, budget, teams)).orElse(null);
    }

    public TeamResolver teams() { return teams; }

    public CreditBudget.State credits() { return budget.state(); }

    public boolean hasApiKey() { return api != null; }

    // ---------- Carga ----------

    private Loaded loaded() throws IOException {
        Loaded l = loaded;
        return l != null ? l : reload();
    }

    public synchronized Loaded reload() throws IOException {
        ModelStore.Bundle bundle = new ModelStore(paths.models()).current();
        if (bundle == null) throw new IOException("Todavía no hay un modelo. Ejecuta: train");
        List<Match> matches = MatchCsv.read(paths.processed().resolve("matches.csv"));
        List<RawMatch> raw = new CleanPipeline(paths).readRaw(live.scoresAsRaw());
        loaded = new Loaded(matches, raw, new PredictionService(matches, bundle, teams), bundle.meta().version());
        return loaded;
    }

    /** Vuelve a cargar si otro proceso (por ejemplo, la tarea de Windows) cambió los datos o el modelo. */
    public void reloadIfChanged() throws IOException {
        Loaded l = loaded;
        if (l == null) return;
        boolean model = !l.version().equals(new ModelStore(paths.models()).currentVersion());
        if (model || MatchCsv.read(paths.processed().resolve("matches.csv")).size() != l.matches().size()) reload();
    }

    // ---------- Actualización ----------

    private Optional<ProcessLock> lock() throws IOException {
        return ProcessLock.tryAcquire(paths.root().resolve("data/update.lock"));
    }

    /** Proceso completo. Devuelve vacío si ya hay otra actualización en curso. */
    public Optional<UpdateStatus> update(boolean manual) throws IOException {
        try (ProcessLock l = lock().orElse(null)) {
            if (l == null) return Optional.empty();
            refreshLive(manual);
            UpdateStatus s = fullUpdate();
            Files2.writeAtomic(statusFile(), Json.MAPPER.writeValueAsBytes(s));
            publish();
            return Optional.of(s);
        }
    }

    /**
     * Revisión frecuente: partidos, y cuotas o marcadores solo si corresponde. Si llegan marcadores nuevos o aún no
     * se hizo la actualización diaria, ejecuta el proceso completo.
     */
    public void tick() throws IOException {
        boolean full;
        try (ProcessLock l = lock().orElse(null)) {
            if (l == null) return;
            full = refreshLive(false);
            publish();
        }
        UpdateStatus s = status();
        var now = clock.instant().atZone(KickoffNormalizer.MEXICO);
        boolean dailyDone = s != null && s.finishedAt().atZone(KickoffNormalizer.MEXICO).toLocalDate()
                .equals(now.toLocalDate()) && s.finishedAt().atZone(KickoffNormalizer.MEXICO).getHour() >= 9;
        if (full || (now.getHour() >= 9 && !dailyDone)) update(false);
    }

    private Path statusFile() { return paths.live().resolve("status.json"); }

    public UpdateStatus status() throws IOException {
        return Files.exists(statusFile()) ? Json.MAPPER.readValue(statusFile().toFile(), UpdateStatus.class) : null;
    }

    /** Devuelve true si llegaron marcadores nuevos. Un fallo de C conserva los datos anteriores. */
    private boolean refreshLive(boolean manual) throws IOException {
        if (api == null) return false;
        Instant now = clock.instant();
        try {
            // Se revisa a menudo si toca pedir cuotas, pero los partidos solo se consultan cada 30 minutos.
            Instant last = live.events().fetchedAt();
            if (manual || last == null || !budget.known()
                    || Duration.between(last, now).compareTo(EVENTS_EVERY) >= 0) {
                List<Event> events = api.events();
                live.saveEvents(events, now);
                remember(events);
            }
        } catch (IOException e) {
            LOG.warn("The Odds API: {}", e.getMessage());
            return false;
        }
        SpendPolicy.Usage usage = usage().on(KickoffNormalizer.mexicoDate(now));
        List<Instant> today = schedule(now).stream()
                .filter(u -> u.date().equals(KickoffNormalizer.mexicoDate(now)) && u.eventId() != null)
                .map(Upcoming::kickoff).filter(k -> k != null && k.isAfter(now)).toList();
        if (SpendPolicy.odds(usage, today, now, manual) && budget.canSpend(2)) {
            usage = new SpendPolicy.Usage(usage.date(), usage.odds() + 1, usage.scores(), now, usage.lastScores());
            saveUsage(usage);
            try {
                live.saveOdds(api.odds(), now);
            } catch (IOException e) {
                LOG.warn("Cuotas: {}", e.getMessage());
            }
        }
        List<String> known = live.scores().items().stream().map(LiveData.Score::eventId).toList();
        List<Instant> pending = new ArrayList<>(seen().values().stream().filter(e -> !known.contains(e.id()))
                // Una hora provisional no indica cuándo termina el partido: gastaría créditos sin motivo.
                .filter(e -> !Schedule.placeholder(e.kickoff()))
                .map(Event::kickoff).toList());
        // También los resultados de Wikipedia sin confirmar, aunque la app no estuviera abierta antes del partido.
        List<LiveData.Score> saved = live.scores().items();
        unconfirmed(loaded().raw(), loaded().matches(), KickoffNormalizer.mexicoDate(now)).stream()
                .filter(r -> r.source() == Source.B && r.time() != null)
                .filter(r -> saved.stream().noneMatch(s -> s.home().equals(r.home()) && s.away().equals(r.away())
                        && Math.abs(ChronoUnit.DAYS.between(KickoffNormalizer.mexicoDate(s.kickoff()), r.date())) <= 1))
                .forEach(r -> pending.add(r.date().atTime(r.time()).atZone(KickoffNormalizer.MEXICO).toInstant()));
        if (SpendPolicy.scores(usage, pending, now) && budget.canSpend(2)) {
            saveUsage(new SpendPolicy.Usage(usage.date(), usage.odds(), usage.scores() + 1, usage.lastOdds(), now));
            try {
                int before = known.size();
                live.addScores(api.scores(), now);
                return live.scores().items().size() > before;
            } catch (IOException e) {
                LOG.warn("Marcadores: {}", e.getMessage());
            }
        }
        return false;
    }

    private SpendPolicy.Usage usage() throws IOException {
        Path f = paths.live().resolve("usage.json");
        return Files.exists(f) ? Json.MAPPER.readValue(f.toFile(), SpendPolicy.Usage.class)
                : new SpendPolicy.Usage(null, 0, 0, null, null);
    }

    private void saveUsage(SpendPolicy.Usage u) throws IOException {
        Files2.writeAtomic(paths.live().resolve("usage.json"), Json.MAPPER.writeValueAsBytes(u));
    }

    /** Los partidos desaparecen de /events al empezar; se recuerdan para saber qué marcadores faltan. */
    private Map<String, Event> seen() throws IOException {
        Path f = paths.live().resolve("seen.json");
        return Files.exists(f) ? Json.MAPPER.readValue(f.toFile(), new TypeReference<LinkedHashMap<String, Event>>() {})
                : new LinkedHashMap<>();
    }

    private void remember(List<Event> events) throws IOException {
        Map<String, Event> all = seen();
        events.forEach(e -> all.put(e.id(), e));
        Instant limit = clock.instant().minus(Duration.ofDays(10));
        all.values().removeIf(e -> e.kickoff().isBefore(limit));
        Files2.writeAtomic(paths.live().resolve("seen.json"), Json.MAPPER.writeValueAsBytes(all));
    }

    private UpdateStatus fullUpdate() throws IOException {
        UpdateStatus old = status();
        Map<String, Instant> lastOk = new LinkedHashMap<>(old == null ? Map.of() : old.lastOk());
        Map<String, Downloader.Status> sources = new Downloader(http, new RawStore(paths.raw())).downloadAll();
        sources.forEach((k, v) -> {
            if (v.ok()) lastOk.put(k, clock.instant());
        });
        String retrain = "No se revisó";
        int settled = 0;
        try {
            CleanPipeline.Output out = new CleanPipeline(paths).run(live.scoresAsRaw());
            if (!out.report().passed()) {
                return new UpdateStatus(clock.instant(), sources, lastOk, false, out.report().problems(),
                        "Se conservan los datos y el modelo anteriores", 0, null);
            }
            List<Match> matches = out.result().accepted();
            // Primero se cierra con el modelo que hizo las predicciones; después se reentrena.
            settled = ledger().settle(matches);
            retrain = retrain(matches);
            reload();
            return new UpdateStatus(clock.instant(), sources, lastOk, true, List.of(), retrain, settled, null);
        } catch (IOException | RuntimeException e) {
            LOG.error("La actualización falló: {}", e.getMessage());
            return new UpdateStatus(clock.instant(), sources, lastOk, false, List.of(), retrain, settled,
                    e.getMessage());
        }
    }

    private String retrain(List<Match> matches) throws IOException {
        ModelStore store = new ModelStore(paths.models());
        ModelStore.Bundle current = store.current();
        RetrainPolicy.Decision d = RetrainPolicy.decide(matches, current == null ? null : current.meta());
        if (!d.retrain()) return "No hace falta: " + d.reason();
        try {
            return "Modelo " + trainNow(matches).version() + ": " + d.reason();
        } catch (IOException | RuntimeException e) {
            if (current == null) throw e;
            return "Falló (" + e.getMessage() + "); sigue activo el modelo " + current.meta().version();
        }
    }

    /** Entrena con la configuración fijada y las reglas de la prueba final. */
    public ModelStore.Meta trainNow(List<Match> matches) throws IOException {
        Path sel = paths.models().resolve("selection.json");
        Path test = paths.models().resolve("test_result.json");
        if (!Files.exists(sel) || !Files.exists(test)) {
            throw new IOException("Faltan la configuración o la prueba final. Ejecuta: validate y test");
        }
        return new ModelStore(paths.models()).train(matches, Json.MAPPER.readValue(sel.toFile(), Selection.class),
                Json.MAPPER.readValue(test.toFile(), FinalTest.Result.class)).meta();
    }

    // ---------- Partidos y sugerencias ----------

    private boolean liveAvailable(Instant now) throws IOException {
        Instant at = live.events().fetchedAt();
        return api != null && at != null && Duration.between(at, now).compareTo(MAX_EVENTS_AGE) <= 0;
    }

    private List<Upcoming> schedule(Instant now) throws IOException {
        List<FootballDataParser.Fixture> fixtures = List.of();
        RawStore store = new RawStore(paths.raw());
        if (store.has(FootballDataClient.FIXTURES)) {
            fixtures = new FootballDataParser(teams).parseFixtures(store.read(FootballDataClient.FIXTURES));
        }
        return Schedule.build(loaded().raw(), live.events().items(), fixtures, liveAvailable(now), now);
    }

    /** Motivos que impiden cualquier sugerencia. */
    private List<String> paused(Instant now) throws IOException {
        List<String> out = new ArrayList<>();
        UpdateStatus s = status();
        Instant wiki = s == null ? null : s.lastOk().get("Wikipedia");
        if (wiki == null || Duration.between(wiki, now).compareTo(MAX_DATA_AGE) > 0) {
            out.add("Los datos no están al día: hay que actualizar");
        } else if (!s.qualityPassed()) {
            out.add("La última actualización no pasó los controles");
        }
        List<double[]> p = new ArrayList<>();
        List<Integer> y = new ArrayList<>();
        for (PickLedger.Final f : ledger().finals().values()) {
            if (f.published().kind() == Kind.PREDICTION && f.settled() != null) {
                int h = f.settled().homeGoals();
                int a = f.settled().awayGoals();
                p.add(f.published().probabilities());
                y.add(h > a ? 0 : h == a ? 1 : 2);
            }
        }
        if (driftDetected(p, y, loaded().predictions().meta().frequency())) {
            out.add("En los últimos " + DRIFT_MATCHES + " partidos, el modelo predijo peor que la frecuencia histórica");
        }
        return out;
    }

    static boolean driftDetected(List<double[]> p, List<Integer> y, double[] frequency) {
        int n = p.size();
        if (n < DRIFT_MATCHES) return false;
        double model = 0;
        double base = 0;
        for (int i = n - DRIFT_MATCHES; i < n; i++) {
            model += Metrics.logLoss(p.get(i), y.get(i));
            base += Metrics.logLoss(frequency, y.get(i));
        }
        return model > base;
    }

    /** Resultados recientes ya publicados que aún no se han confirmado: la forma del equipo está incompleta. */
    static List<RawMatch> unconfirmed(List<RawMatch> raw, List<Match> accepted, LocalDate today) {
        LocalDate from = today.minusDays(PENDING_DAYS);
        return raw.stream()
                .filter(r -> r.source() == Source.B || r.source() == Source.C)
                .filter(r -> r.status() == RawMatch.Status.PLAYED && !r.date().isBefore(from))
                .filter(r -> accepted.stream().noneMatch(m -> m.home().equals(r.home()) && m.away().equals(r.away())
                        && Math.abs(ChronoUnit.DAYS.between(m.date(), r.date())) <= 1))
                .toList();
    }

    private MatchView view(Upcoming u, List<String> paused, List<RawMatch> pending, Instant now) throws IOException {
        Loaded l = loaded();
        EventOdds odds = u.eventId() == null ? null : live.odds().items().stream()
                .filter(o -> o.eventId().equals(u.eventId())).findFirst().orElse(null);
        boolean fresh = odds != null && odds.average() != null && odds.fresh(now);
        List<String> external = new ArrayList<>(paused);
        if (u.status() != TimeStatus.CONFIRMED) external.add("El horario no está confirmado");
        for (String t : List.of(u.home(), u.away())) {
            if (pending.stream().anyMatch(r -> r.home().equals(t) || r.away().equals(t))) {
                external.add("Falta confirmar un resultado reciente de " + teams.team(t).name());
            }
        }
        String home = teams.team(u.home()).name();
        String away = teams.team(u.away()).name();
        LeagueView.Context context = LeagueView.context(l.matches(), u.home(), u.away());
        try {
            PredictionService.Result r = l.predictions().predict(new MatchContext(u.tournament(), u.date(), u.home(),
                    u.away(), u.stage(), u.matchday(), u.leg(), null), odds == null ? null : odds.average(), fresh,
                    external);
            LiveData.Best best = null;
            if (r.value() != null && odds != null && odds.best().size() == 3) {
                best = odds.best().get(r.value().market().ordinal());
            }
            return new MatchView(u, home, away, r, odds, fresh, best == null ? null : best.bookmaker(),
                    best == null ? null : best.price(), totals(r, odds, fresh), null, context);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return new MatchView(u, home, away, null, odds, fresh, null, null, List.of(), e.getMessage(), context);
        }
    }

    /** Solo si las sugerencias de goles siguen activas: si no superan lo normal, su "valor" no tiene sentido. */
    private List<TotalValue> totals(PredictionService.Result r, EventOdds odds, boolean fresh) throws IOException {
        ModelStore.Meta meta = loaded().predictions().meta();
        PickRules.FamilyRule rule = meta.rules().get(Market.Family.GOALS);
        if (!fresh || !r.blockers().isEmpty() || rule == null || rule.status() != PickRules.Status.ACTIVE) {
            return List.of();
        }
        List<TotalValue> out = new ArrayList<>();
        for (LiveData.Total t : odds.totals()) {
            for (Market m : Market.values()) {
                boolean over = m.name().startsWith("OVER_");
                if (m.family != Market.Family.GOALS || !m.label.contains(String.valueOf(t.line()))) continue;
                double p = r.markets().get(m.ordinal()).probability();
                double price = over ? t.over() : t.under();
                double ev = PickRules.expectedValue(p * (1 - meta.selection().valueMargin()), price);
                LiveData.Best best = over ? t.bestOver() : t.bestUnder();
                if (ev >= PickRules.MIN_VALUE) {
                    out.add(new TotalValue(m.label, p, price, ev, best.bookmaker(), best.price()));
                }
            }
        }
        return out;
    }

    public TodayView today() throws IOException {
        reloadIfChanged();
        Instant now = clock.instant();
        LocalDate today = KickoffNormalizer.mexicoDate(now);
        Loaded l = loaded();
        List<String> paused = paused(now);
        List<RawMatch> pending = unconfirmed(l.raw(), l.matches(), today);
        List<MatchView> current = new ArrayList<>();
        List<MatchView> upcoming = new ArrayList<>();
        for (Upcoming u : schedule(now)) {
            if (u.date().isAfter(today.plusDays(UPCOMING_DAYS))) continue;
            (u.date().equals(today) ? current : upcoming).add(view(u, paused, pending, now));
        }
        List<PlayedView> played = new ArrayList<>();
        l.matches().stream().filter(m -> m.date().equals(today)).forEach(m -> played.add(new PlayedView(m.date(),
                teams.team(m.home()).name(), teams.team(m.away()).name(), m.homeGoals(), m.awayGoals(), false)));
        pending.stream().filter(r -> r.date().equals(today) && r.hasScore()).filter(r -> r.source() == Source.C
                || pending.stream().noneMatch(c -> c.source() == Source.C && c.home().equals(r.home())))
                .forEach(r -> played.add(new PlayedView(r.date(), teams.team(r.home()).name(),
                        teams.team(r.away()).name(), r.homeGoals(), r.awayGoals(), true)));
        boolean isLive = liveAvailable(now);
        String note = isLive ? "" : api == null ? "Sin clave de The Odds API: datos de respaldo, no en vivo"
                : "The Odds API no está disponible: datos de respaldo, no en vivo";
        return new TodayView(now, today, isLive, note, paused, current, played, upcoming,
                LeagueView.recent(l.matches(), 8));
    }

    public LeagueView.Standings standings() throws IOException {
        reloadIfChanged();
        return LeagueView.standings(loaded().matches());
    }

    /** Predicción manual: no entra en el historial. */
    public PredictionService.Result predict(MatchContext c, Odds odds) throws IOException {
        return loaded().predictions().predict(c, odds, odds != null, List.of());
    }

    /** Guarda en el historial las predicciones y sugerencias vigentes antes de cada partido. */
    private void publish() throws IOException {
        TodayView t = today();
        PickLedger ledger = ledger();
        List<MatchView> all = new ArrayList<>(t.matches());
        all.addAll(t.upcoming());
        for (MatchView v : all) {
            Upcoming u = v.match();
            PredictionService.Result r = v.prediction();
            if (r == null || u.status() != TimeStatus.CONFIRMED) {
                ledger.withdraw(Kind.PREDICTABLE, u.key());
                ledger.withdraw(Kind.VALUE, u.key());
                continue;
            }
            ledger.publish(Kind.PREDICTION, u.key(), u.kickoff(), u.date(), u.home(), u.away(), null, null, r.main(),
                    null, null, r.modelVersion());
            PredictionService.Suggestion s = r.suggestion();
            if (s == null) {
                ledger.withdraw(Kind.PREDICTABLE, u.key());
            } else {
                ledger.publish(Kind.PREDICTABLE, u.key(), u.kickoff(), u.date(), u.home(), u.away(), s.market(),
                        s.probability(), null, s.baseRate(), price(s.market(), v), r.modelVersion());
            }
            if (r.value() == null) {
                // Si las cuotas solo caducaron, la sugerencia publicada sigue siendo la última válida.
                if (v.oddsFresh() || !r.blockers().isEmpty()) ledger.withdraw(Kind.VALUE, u.key());
            } else {
                ledger.publish(Kind.VALUE, u.key(), u.kickoff(), u.date(), u.home(), u.away(), r.value().market(),
                        r.value().probability(), null, null, r.value().averageOdds(), r.modelVersion());
            }
        }
    }

    /** Cuota promedio de una opción; null si no hay cuotas recientes para ella. */
    private static Double price(Market m, MatchView v) {
        if (!v.oddsFresh()) return null;
        Odds o = v.odds().average();
        return switch (m) {
            case HOME -> o.home();
            case DRAW -> o.draw();
            case AWAY -> o.away();
            default -> v.odds().totals().stream().filter(t -> m.family == Market.Family.GOALS
                    && m.label.contains(String.valueOf(t.line()))).findFirst()
                    .map(t -> m.name().startsWith("OVER_") ? t.over() : t.under()).orElse(null);
        };
    }

    public record ModelSummary(String version, Instant trainedAt, LocalDate dataEnd, int matches, String chosen) {}

    public ModelSummary modelSummary() throws IOException {
        ModelStore.Meta m = loaded().predictions().meta();
        return new ModelSummary(m.version(), m.trainedAt(), m.dataEnd(), m.matches(), m.selection().chosen());
    }

    // ---------- Historial ----------

    private PickLedger ledger() throws IOException {
        return new PickLedger(paths.picks().resolve("ledger.jsonl"), clock);
    }

    public LedgerView history() throws IOException {
        List<PickLedger.Final> finals = new ArrayList<>(ledger().finals().values());
        List<LedgerStats> stats = new ArrayList<>();
        for (Kind k : List.of(Kind.PREDICTABLE, Kind.VALUE)) {
            List<PickLedger.Entry> done = finals.stream().map(PickLedger.Final::settled)
                    .filter(e -> e != null && e.kind() == k).toList();
            int hits = (int) done.stream().filter(PickLedger.Entry::won).count();
            List<PickLedger.Entry> priced = done.stream().filter(e -> e.odds() != null).toList();
            Double roi = priced.isEmpty() ? null : priced.stream()
                    .mapToDouble(e -> e.won() ? e.odds() - 1 : -1).average().orElseThrow();
            Double expected = done.isEmpty() ? null : done.stream()
                    .mapToDouble(PickLedger.Entry::probability).average().orElseThrow();
            stats.add(new LedgerStats(k, done.size(), hits, expected, priced.size(), roi));
        }
        Map<String, String> names = new LinkedHashMap<>();
        teams.all().forEach(t -> names.put(t.id(), t.name()));
        List<PickLedger.Final> shown = finals.stream().filter(f -> f.published().kind() != Kind.PREDICTION)
                .sorted(Comparator.comparing((PickLedger.Final f) -> f.published().kickoff()).reversed()).toList();
        return new LedgerView(stats, shown, names);
    }
}
