package mx.ligamx.predictor.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.logging.Level;
import java.util.logging.Logger;
import mx.ligamx.predictor.app.AppService;
import mx.ligamx.predictor.app.ManualRequest;
import mx.ligamx.predictor.app.ModelStore;
import mx.ligamx.predictor.automation.UpdateScheduler;
import mx.ligamx.predictor.clean.CleanPipeline;
import mx.ligamx.predictor.clean.KickoffNormalizer;
import mx.ligamx.predictor.clean.QualityGate;
import mx.ligamx.predictor.clean.MatchCsv;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.Stage;
import mx.ligamx.predictor.evaluation.FinalTest;
import mx.ligamx.predictor.evaluation.Metrics;
import mx.ligamx.predictor.evaluation.Selection;
import mx.ligamx.predictor.evaluation.Validator;
import mx.ligamx.predictor.ingest.Downloader;
import mx.ligamx.predictor.ingest.RawStore;
import mx.ligamx.predictor.util.Files2;
import mx.ligamx.predictor.util.HttpFetcher;
import mx.ligamx.predictor.util.Json;
import mx.ligamx.predictor.util.Paths2;
import mx.ligamx.predictor.web.WebServer;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(name = "ligamx", mixinStandardHelpOptions = true, scope = CommandLine.ScopeType.INHERIT, version = "1.0.0",
        description = "Predictor de Liga MX", subcommands = {Main.Download.class, Main.Clean.class, Main.Validate.class,
                Main.Test.class, Main.Train.class, Main.Today.class, Main.Update.class,
                Main.Predict.class, Main.Serve.class, Main.Rollback.class})
public class Main implements Runnable {
    @Override
    public void run() { CommandLine.usage(this, System.out); }

    // Se guarda la referencia: si no, Java puede descartar el nivel configurado.
    private static final Logger TRIBUO = Logger.getLogger("org.tribuo");

    public static void main(String[] args) {
        TRIBUO.setLevel(Level.WARNING);
        System.exit(new CommandLine(new Main()).execute(args));
    }

    @Command(name = "download", description = "Descarga los datos gratuitos")
    static class Download implements Callable<Integer> {
        @Override
        public Integer call() throws Exception {
            Map<String, Downloader.Status> r =
                    new Downloader(new HttpFetcher(), new RawStore(Paths2.fromSystem().raw())).downloadAll();
            r.forEach((k, v) -> System.out.println((v.ok() ? "OK    " : "ERROR ") + k + ": " + v.detail()));
            return r.values().stream().allMatch(Downloader.Status::ok) ? 0 : 1;
        }
    }

    @Command(name = "clean", description = "Limpia y cruza los datos, y genera el informe de calidad")
    static class Clean implements Callable<Integer> {
        @Override
        public Integer call() throws Exception {
            CleanPipeline.Output out = new CleanPipeline(Paths2.fromSystem())
                    .run(new mx.ligamx.predictor.live.LiveStore(Paths2.fromSystem().live()).scoresAsRaw());
            print(out);
            return out.report().passed() ? 0 : 2;
        }

        static void print(CleanPipeline.Output out) {
            QualityGate.Report r = out.report();
            System.out.println("Registros leídos: " + CleanPipeline.rawCounts(out.raw()));
            System.out.printf("football-data: %d filas = %d aceptadas + %d rechazadas + %d ilegibles%n",
                    r.totalA(), r.acceptedA(), r.rejectedA(), r.unreadableA());
            System.out.println("Partidos aceptados: " + out.result().accepted().size() + " " + r.byConfidence());
            System.out.println("Fuentes que coinciden: " + r.bySources());
            System.out.println("Rechazados: " + r.byReason());
            System.out.println("Conflictos resueltos por mayoría: " + r.conflicts());
            r.byTournament().forEach((k, v) -> System.out.printf("  %s %d/%d (%.1f%%)%n",
                    k, v.accepted(), v.inA(), 100 * v.rate()));
            System.out.println(r.passed() ? "CONTROL DE CALIDAD: APROBADO"
                    : "CONTROL DE CALIDAD: NO APROBADO -> " + r.problems());
        }
    }

    /** Devuelve los partidos limpios solo si el control de calidad está aprobado. */
    static List<Match> trainingData(Paths2 paths) throws Exception {
        Path report = paths.reports().resolve("data_quality.json");
        if (!Files.exists(report) || !Json.MAPPER.readTree(report.toFile()).path("passed").asBoolean(false)) {
            throw new IllegalStateException("El control de calidad no está aprobado. Ejecuta primero: clean");
        }
        return MatchCsv.read(paths.processed().resolve("matches.csv"));
    }

    @Command(name = "validate", description = "Compara modelos y fija la configuración, sin usar la prueba final")
    static class Validate implements Callable<Integer> {
        @Option(names = "--force", description = "Cambia la configuración aunque la prueba final ya se haya usado")
        boolean force;

        @Override
        public Integer call() throws Exception {
            Paths2 paths = Paths2.fromSystem();
            Path usage = paths.models().resolve("test_usage.json");
            if (Files.exists(usage) && !force) {
                System.out.println("La prueba final ya se usó. Con --force puedes cambiar la configuración, pero "
                        + "solo se podrá evaluar con partidos futuros.");
                return 1;
            }
            List<Match> matches = trainingData(paths);
            String sha = Files2.sha256(Files.readAllBytes(paths.processed().resolve("matches.csv")));
            long t0 = System.currentTimeMillis();
            Validator.Output out = new Validator(System.out::println).run(matches, sha);
            Files2.writeAtomic(paths.models().resolve("selection.json"),
                    Json.MAPPER.writeValueAsBytes(out.selection()));
            Files2.writeAtomic(paths.reports().resolve("validation.json"), Json.MAPPER.writeValueAsBytes(out));
            print(out);
            System.out.printf("Tiempo: %d s%n", (System.currentTimeMillis() - t0) / 1000);
            return 0;
        }

        static void print(Validator.Output out) {
            System.out.println("Candidatos en validación (las métricas son optimistas):");
            System.out.printf("%-16s %5s %8s %7s %7s %7s %7s %7s%n", "modelo", "n", "logloss", "RPS", "Brier",
                    "acierto", "F1", "ECE");
            out.candidates().forEach((k, r) -> printRow(k, r));
            Selection s = out.selection();
            System.out.println("Elegido: " + s.chosen() + "; por torneo: " + out.validationTournaments());
            for (int i = 0; i < s.members().size(); i++) {
                System.out.printf("  peso %.3f  %s%n", s.weights()[i], s.members().get(i));
            }
            System.out.printf("Con cuotas: mercado %.4f, modelo %.4f, combinado %.4f -> se usa: %s %s%n",
                    out.marketLogLoss(), out.modelLogLossWithOdds(), out.blendedLogLoss(), s.useMarket(),
                    java.util.Arrays.toString(s.marketCoef()));
            s.rules().forEach((f, r) -> System.out.printf("  %-18s %-12s umbral %.2f  %d/%d aciertos, normal %.1f%%, Wilson %.3f%n",
                    f.label, r.status(), r.threshold(), r.validation().hits(), r.validation().cases(),
                    100 * r.validation().baseRate(), r.validation().wilsonLower()));
            System.out.println("ROI simulado 1X2 en validación: " + out.valueRoi() + "; margen " + s.valueMargin());
        }

        static void printRow(String name, Metrics.Report r) {
            System.out.printf("%-16s %5d %8.4f %7.4f %7.4f %6.1f%% %7.3f %7.3f%n", name, r.n(), r.logLoss(), r.rps(),
                    r.brier(), 100 * r.accuracy(), r.macroF1(), r.ece());
        }
    }

    @Command(name = "test", description = "Ejecuta la prueba final una sola vez, con la configuración ya fijada")
    static class Test implements Callable<Integer> {
        @Option(names = "--rehearsal", description = "Ensayo con los torneos de validación; no usa la prueba final")
        boolean rehearsal;

        @Override
        public Integer call() throws Exception {
            Paths2 paths = Paths2.fromSystem();
            Path usage = paths.models().resolve("test_usage.json");
            if (!rehearsal && Files.exists(usage)) {
                System.out.println("La prueba final ya se usó: " + Files.readString(usage));
                return 1;
            }
            Selection sel = Json.MAPPER.readValue(paths.models().resolve("selection.json").toFile(), Selection.class);
            List<Match> matches = trainingData(paths);
            String sha = Files2.sha256(Files.readAllBytes(paths.processed().resolve("matches.csv")));
            if (!sha.equals(sel.dataSha256())) {
                System.out.println("Los datos cambiaron después de la validación. Ejecuta validate de nuevo.");
                return 1;
            }
            if (rehearsal) {
                // Los partidos de la prueba se eliminan antes de calcular nada.
                List<Match> visible = matches.stream().filter(m -> !m.date().isAfter(sel.dataEnd())
                        && !sel.test().contains(m.tournament())).toList();
                System.out.println("ENSAYO con los torneos de validación (no es la prueba final)");
                print(FinalTest.run(sel, visible, sel.validation(), sha));
                return 0;
            }
            // El uso se registra antes de calcular: si algo falla después, queda constancia del intento.
            Files2.writeAtomic(usage, Json.MAPPER.writeValueAsBytes(Map.of("startedAt",
                    java.time.Instant.now().toString(), "tournaments", sel.test(), "dataSha256", sha,
                    "selectionSha256", Files2.sha256(Files.readAllBytes(paths.models().resolve("selection.json"))))));
            FinalTest.Result r = FinalTest.run(sel, matches, sel.test(), sha);
            byte[] json = Json.MAPPER.writeValueAsBytes(r);
            Files2.writeAtomic(paths.models().resolve("test_result.json"), json);
            Files2.writeAtomic(paths.reports().resolve("test.json"), json);
            print(r);
            return 0;
        }

        static void print(FinalTest.Result r) {
            System.out.println("Torneos " + r.tournaments() + ": " + r.n() + " partidos");
            System.out.printf("%-16s %5s %8s %7s %7s %7s %7s %7s%n", "modelo", "n", "logloss", "RPS", "Brier",
                    "acierto", "F1", "ECE");
            r.models().forEach(Validate::printRow);
            System.out.printf("Siempre local: %.1f%% de acierto%n", 100 * r.alwaysHomeAccuracy());
            Validate.printRow("(mismos) " + "MERCADO", r.market());
            Validate.printRow("(mismos) modelo", r.chosenOnMarketMatches());
            Validate.printRow("(mismos)+cuotas", r.withOdds());
            System.out.println("Diferencia de log loss de " + r.chosen() + " (negativa = mejor), IC 95%:");
            r.comparisons().forEach(c -> System.out.printf("  %-30s %+.4f [%+.4f, %+.4f] n=%d%n", c.reference(),
                    c.difference().mean(), c.difference().low(), c.difference().high(), c.n()));
            System.out.println("Por torneo: " + r.byTournament());
            System.out.println("Por fase: " + r.byStage());
            System.out.println("Con una sola fuente: " + r.singleSource());
            System.out.printf("Marcador: log loss %.4f (original) / %.4f (ajustado); MAE de goles %.3f / %.3f%n",
                    r.goals().scoreLogLossRaw(), r.goals().scoreLogLossAdjusted(), r.goals().maeHome(),
                    r.goals().maeAway());
            r.goals().brierRawAdjustedBase().forEach((k, v) -> System.out.printf(
                    "  Brier %-18s original %.4f, ajustado %.4f, frecuencia %.4f%n", k, v[0], v[1], v[2]));
            System.out.println("Sugerencias:");
            r.rules().forEach((f, x) -> System.out.printf("  %-18s %-12s %d/%d = %.1f%%, normal %.1f%% (validación %.1f%%)%n",
                    f.label, x.status(), x.test().hits(), x.test().cases(), 100 * x.test().rate(), 100 * x.test().baseRate(),
                    100 * x.validation().rate()));
            System.out.printf("ROI 1X2 simulado: %+.1f%% [%+.1f%%, %+.1f%%], %d apuestas, %d ganadas, peor racha %d -> %s%n",
                    100 * r.value().roi().mean(), 100 * r.value().roi().low(), 100 * r.value().roi().high(),
                    r.value().bets(), r.value().wins(), r.value().worstStreak(),
                    r.valueProven() ? "intervalo positivo (no garantiza ganancias)" : "VALOR NO DEMOSTRADO");
        }
    }

    static AppService app() throws Exception {
        return new AppService(Paths2.fromSystem(), java.time.Clock.systemUTC(), new HttpFetcher());
    }

    @Command(name = "train", description = "Entrena el modelo de producción con la configuración fijada")
    static class Train implements Callable<Integer> {
        @Override
        public Integer call() throws Exception {
            ModelStore.Meta m = app().trainNow(trainingData(Paths2.fromSystem()));
            System.out.printf("Modelo %s activo: %d partidos hasta %s%n", m.version(), m.matches(), m.dataEnd());
            System.out.println("Ventaja sobre la frecuencia histórica demostrada: " + m.advantageProven()
                    + "; el mercado fue mejor: " + m.marketBetter() + "; valor demostrado: " + m.valueProven());
            return 0;
        }
    }

    @Command(name = "update", description = "Actualiza datos, historial, modelo y sugerencias")
    static class Update implements Callable<Integer> {
        @Override
        public Integer call() throws Exception {
            AppService app = app();
            var r = app.update(false);
            if (r.isEmpty()) {
                System.out.println("Ya hay otra actualización en curso.");
                return 3;
            }
            AppService.UpdateStatus s = r.get();
            s.sources().forEach((k, v) -> System.out.println((v.ok() ? "OK    " : "ERROR ") + k + ": " + v.detail()));
            System.out.println("Control de calidad: " + (s.qualityPassed() ? "aprobado" : "NO aprobado " + s.problems()));
            System.out.println("Modelo: " + s.retrain());
            System.out.println("Sugerencias y predicciones cerradas: " + s.settled());
            System.out.println("Créditos: " + app.credits());
            if (s.error() != null) System.out.println("Error: " + s.error());
            return s.error() == null && s.qualityPassed() ? 0 : 2;
        }
    }

    @Command(name = "today", description = "Muestra los partidos de hoy, los próximos y las sugerencias")
    static class Today implements Callable<Integer> {
        @Override
        public Integer call() throws Exception {
            AppService.TodayView t = app().today();
            System.out.println("Hoy en México: " + t.today() + (t.live() ? " (en vivo)" : " | " + t.liveNote()));
            t.paused().forEach(x -> System.out.println("SUGERENCIAS EN PAUSA: " + x));
            t.played().forEach(p -> System.out.printf("  Jugado: %s %d-%d %s%s%n", p.homeName(), p.homeGoals(),
                    p.awayGoals(), p.awayName(), p.provisional() ? " (provisional)" : ""));
            if (t.matches().isEmpty()) System.out.println("Hoy no hay partidos por jugar.");
            t.matches().forEach(Today::print);
            if (t.matches().stream().noneMatch(m -> m.prediction() != null && m.prediction().suggestion() != null)) {
                System.out.println("Hoy no hay sugerencias.");
            }
            System.out.println("--- Próximos partidos");
            t.upcoming().forEach(Today::print);
            System.out.println("Solo para mayores de 18 años. Son estimaciones: puedes perder dinero.");
            return 0;
        }

        static void print(AppService.MatchView v) {
            var u = v.match();
            String time = u.kickoff() == null ? "hora por definir"
                    : u.kickoff().atZone(KickoffNormalizer.MEXICO).toLocalTime().toString();
            System.out.printf("%s %s  %s vs %s  [%s%s] %s%s%n", u.date(), time, v.homeName(), v.awayName(), u.stage(),
                    u.leg() == 0 ? "" : u.leg() == 1 ? " ida" : " vuelta",
                    switch (u.status()) {
                        case CONFIRMED -> "horario confirmado";
                        case CONFLICT -> "HORARIO SIN CONFIRMAR";
                        case UNCONFIRMED -> "horario sin confirmar";
                    }, u.note().isEmpty() ? "" : ". " + u.note());
            var r = v.prediction();
            if (r == null) {
                System.out.println("   Sin predicción: " + v.error());
                return;
            }
            System.out.printf("   Local %.0f%% | Empate %.0f%% | Visitante %.0f%%%s; goles esperados %.1f - %.1f%n",
                    100 * r.shown()[0], 100 * r.shown()[1], 100 * r.shown()[2],
                    r.usesOdds() ? " (con cuotas)" : "", r.expectedHome(), r.expectedAway());
            if (r.suggestion() != null) {
                var s = r.suggestion();
                System.out.printf(
                        "   SUGERENCIA: %s, %.0f%% (normal %.0f%%), cuota mínima justa %.2f; prueba %.0f%% en %d%s%n",
                        s.label(), 100 * s.probability(), 100 * s.baseRate(), s.fairOdds(), 100 * s.historyRate(),
                        s.historyCases(), s.advantageProven() ? "" : " - VENTAJA NO DEMOSTRADA");
            }
            if (r.value() != null) {
                System.out.printf("   Diferencia con el mercado: %s a %.2f (%s)%n", r.value().label(),
                        r.value().averageOdds(), r.value().proven() ? "intervalo positivo" : "VALOR NO DEMOSTRADO");
            }
            if (!r.blockers().isEmpty()) System.out.println("   Sin sugerencia: " + String.join("; ", r.blockers()));
        }
    }

    @Command(name = "predict", description = "Predice un partido. Usa los identificadores de config/teams.csv")
    static class Predict implements Callable<Integer> {
        @Option(names = "--home", required = true, description = "Local, por ejemplo: toluca") String home;
        @Option(names = "--away", required = true, description = "Visitante, por ejemplo: cruzazul") String away;
        @Option(names = "--date", required = true, description = "Fecha (AAAA-MM-DD)") java.time.LocalDate date;
        @Option(names = "--stage", description = "${COMPLETION-CANDIDATES}") Stage stage;
        @Option(names = "--matchday", description = "Jornada") Integer matchday;
        @Option(names = "--leg", description = "1 = ida, 2 = vuelta") Integer leg;
        @Option(names = "--first-leg-home", description = "Goles en la ida del local actual") Integer firstHome;
        @Option(names = "--first-leg-away", description = "Goles en la ida del visitante actual") Integer firstAway;
        @Option(names = "--odds", split = ",", description = "Cuotas local,empate,visitante") Double[] odds;
        @Option(names = "--json", description = "Muestra el resultado completo en JSON") boolean json;

        @Override
        public Integer call() throws Exception {
            try {
                if (odds != null && odds.length != 3) {
                    throw new IllegalArgumentException("Escribe las tres cuotas separadas por comas");
                }
                ManualRequest r = new ManualRequest(home, away, date, stage, matchday, leg, firstHome, firstAway,
                        odds == null ? null : odds[0], odds == null ? null : odds[1], odds == null ? null : odds[2]);
                var p = app().predict(r.context(KickoffNormalizer.mexicoDate(java.time.Instant.now())), r.odds());
                if (json) {
                    System.out.println(Json.MAPPER.writeValueAsString(p));
                    return 0;
                }
                System.out.printf("Local %.1f%% | Empate %.1f%% | Visitante %.1f%%%s%n", 100 * p.shown()[0],
                        100 * p.shown()[1], 100 * p.shown()[2], p.usesOdds() ? " (con cuotas)" : "");
                System.out.printf("Goles esperados: %.2f - %.2f%n", p.expectedHome(), p.expectedAway());
                p.scores().forEach(s -> System.out.printf("  %d-%d %.1f%%%n", s.home(), s.away(), 100 * s.probability()));
                if (p.suggestion() != null) {
                    System.out.printf("Cumple las reglas: %s, %.1f%%%s%n", p.suggestion().label(),
                            100 * p.suggestion().probability(),
                            p.suggestion().advantageProven() ? "" : " (ventaja no demostrada)");
                }
                p.blockers().forEach(b -> System.out.println("Sin sugerencia: " + b));
                p.warnings().forEach(w -> System.out.println("Aviso: " + w));
                return 0;
            } catch (IllegalArgumentException e) {
                System.out.println("Error: " + e.getMessage());
                return 2;
            }
        }
    }

    @Command(name = "serve", description = "Abre la web local e inicia las actualizaciones automáticas")
    static class Serve implements Callable<Integer> {
        @Option(names = "--port", defaultValue = "7070", description = "Puerto (por defecto: 7070)") int port;
        @Option(names = "--no-browser", description = "No abre el navegador") boolean noBrowser;

        @Override
        public Integer call() throws Exception {
            AppService app = app();
            UpdateScheduler scheduler = new UpdateScheduler(app);
            var server = new WebServer(app, scheduler, Paths2.fromSystem()).start(port);
            scheduler.start();
            String url = "http://127.0.0.1:" + server.port();
            System.out.println("Predictor Liga MX: " + url + "  (Ctrl+C para cerrar)");
            if (!noBrowser) {
                try {
                    new ProcessBuilder("explorer.exe", url).start();
                } catch (java.io.IOException e) {
                    System.out.println("Abre la dirección en tu navegador.");
                }
            }
            Thread.currentThread().join();
            return 0;
        }
    }

    @Command(name = "rollback", description = "Vuelve al modelo anterior")
    static class Rollback implements Callable<Integer> {
        @Override
        public Integer call() throws Exception {
            System.out.println("Modelo activo: " + new ModelStore(Paths2.fromSystem().models()).rollback());
            return 0;
        }
    }
}
