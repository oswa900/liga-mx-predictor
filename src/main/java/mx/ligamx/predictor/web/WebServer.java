package mx.ligamx.predictor.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.staticfiles.Location;
import io.javalin.json.JavalinJackson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.ligamx.predictor.app.AppService;
import mx.ligamx.predictor.app.ManualRequest;
import mx.ligamx.predictor.automation.UpdateScheduler;
import mx.ligamx.predictor.clean.KickoffNormalizer;
import mx.ligamx.predictor.clean.TeamResolver;
import mx.ligamx.predictor.live.CreditBudget;
import mx.ligamx.predictor.util.Json;
import mx.ligamx.predictor.util.Paths2;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Servidor web local. Solo escucha en 127.0.0.1 y nunca envía la clave de la API. */
public class WebServer {
    private static final Logger LOG = LoggerFactory.getLogger(WebServer.class);

    private final AppService app;
    private final UpdateScheduler scheduler;
    private final Paths2 paths;

    public WebServer(AppService app, UpdateScheduler scheduler, Paths2 paths) {
        this.app = app;
        this.scheduler = scheduler;
        this.paths = paths;
    }

    /** Con el puerto 0 se usa uno libre (pruebas). */
    public Javalin start(int port) {
        Javalin server = Javalin.create(cfg -> {
            cfg.showJavalinBanner = false;
            cfg.jsonMapper(new JavalinJackson(Json.MAPPER, false));
            cfg.http.maxRequestSize = 20_000L;
            cfg.staticFiles.add("/public", Location.CLASSPATH);
        });
        server.before(WebServer::protect);
        server.get("/api/today", ctx -> ctx.json(app.today()));
        server.get("/api/teams", ctx -> ctx.json(app.teams().all().stream()
                .sorted(Comparator.comparing(TeamResolver.Team::name))
                .map(t -> Map.of("id", t.id(), "name", t.name(), "abbr", t.abbr(), "color1", t.color1(),
                        "color2", t.color2())).toList()));
        server.get("/api/standings", ctx -> ctx.json(app.standings()));
        server.post("/api/predict", this::predict);
        server.get("/api/history", ctx -> ctx.json(app.history()));
        server.get("/api/performance", ctx -> file(ctx, paths.reports().resolve("test.json")));
        server.get("/api/data", this::data);
        server.get("/api/status", ctx -> ctx.json(Map.of("running", scheduler.running())));
        server.post("/api/update", ctx -> {
            String problem = scheduler.request();
            if (problem == null) ctx.status(202).json(Map.of("message", "Actualización iniciada"));
            else ctx.status(409).json(Map.of("error", problem));
        });
        server.exception(IllegalArgumentException.class,
                (e, ctx) -> ctx.status(400).json(Map.of("error", String.valueOf(e.getMessage()))));
        server.exception(JsonProcessingException.class,
                (e, ctx) -> ctx.status(400).json(Map.of("error", "Los datos enviados no son válidos")));
        server.exception(IOException.class, (e, ctx) -> {
            LOG.error("Error en {}: {}", ctx.path(), e.getMessage());
            ctx.status(503).json(Map.of("error", String.valueOf(e.getMessage())));
        });
        return server.start("127.0.0.1", port);
    }

    /**
     * Rechaza otros nombres de host (DNS rebinding) y los POST enviados desde otras páginas web.
     */
    private static void protect(Context ctx) {
        String host = String.valueOf(ctx.header("Host"));
        if (!host.matches("(127\\.0\\.0\\.1|localhost)(:\\d+)?")) throw new ForbiddenResponse("Host no permitido");
        if (!ctx.method().name().equals("GET") && !ctx.method().name().equals("HEAD")) {
            String origin = ctx.header("Origin");
            String type = String.valueOf(ctx.contentType());
            if ((origin != null && !origin.equals("http://" + host)) || !type.startsWith("application/json")) {
                throw new ForbiddenResponse("Solicitud no permitida");
            }
        }
        ctx.header("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'");
        ctx.header("X-Content-Type-Options", "nosniff");
        ctx.header("Referrer-Policy", "no-referrer");
        ctx.header("Cache-Control", "no-store");
    }

    private void predict(Context ctx) throws IOException {
        ManualRequest r = Json.MAPPER.readValue(ctx.body(), ManualRequest.class);
        if (r == null) throw new IllegalArgumentException("Faltan los datos del partido");
        ctx.json(app.predict(r.context(KickoffNormalizer.mexicoDate(Instant.now())), r.odds()));
    }

    private void data(Context ctx) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("quality", read(paths.reports().resolve("data_quality.json")));
        out.put("status", app.status());
        out.put("running", scheduler.running());
        out.put("hasApiKey", app.hasApiKey());
        CreditBudget.State credits = app.credits();
        out.put("credits", credits);
        out.put("creditLimit", CreditBudget.LIMIT);
        out.put("model", app.modelSummary());
        out.put("rejected", lines(paths.processed().resolve("rejected_matches.csv")));
        out.put("conflicts", lines(paths.processed().resolve("conflicts.csv")));
        ctx.json(out);
    }

    private static List<List<String>> lines(Path csv) throws IOException {
        if (!Files.exists(csv)) return List.of();
        try (var parser = org.apache.commons.csv.CSVParser.parse(csv, java.nio.charset.StandardCharsets.UTF_8,
                org.apache.commons.csv.CSVFormat.DEFAULT)) {
            return parser.stream().map(r -> r.stream().toList()).toList();
        }
    }

    private static JsonNode read(Path f) throws IOException {
        return Files.exists(f) ? Json.MAPPER.readTree(f.toFile()) : null;
    }

    private static void file(Context ctx, Path f) throws IOException {
        if (!Files.exists(f)) throw new IOException("Todavía no hay resultados de la prueba final");
        ctx.contentType("application/json").result(Files.readAllBytes(f));
    }
}
