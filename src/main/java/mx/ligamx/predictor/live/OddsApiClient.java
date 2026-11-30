package mx.ligamx.predictor.live;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import mx.ligamx.predictor.clean.KickoffNormalizer;
import mx.ligamx.predictor.clean.TeamResolver;
import mx.ligamx.predictor.domain.Odds;
import mx.ligamx.predictor.live.LiveData.Best;
import mx.ligamx.predictor.live.LiveData.Event;
import mx.ligamx.predictor.live.LiveData.EventOdds;
import mx.ligamx.predictor.live.LiveData.Score;
import mx.ligamx.predictor.live.LiveData.Total;
import mx.ligamx.predictor.util.HttpFetcher;
import mx.ligamx.predictor.util.Json;

/**
 * Cliente de The Odds API (C), solo con endpoints del plan gratis. Los endpoints permitidos están en una lista
 * cerrada, por lo que no se puede llamar a los históricos de pago.
 */
public class OddsApiClient {
    /** Endpoints permitidos y su costo en créditos (comprobado con los encabezados). */
    enum Endpoint {
        EVENTS("events", "dateFormat=iso", 0),
        ODDS("odds", "regions=eu&markets=h2h,totals&oddsFormat=decimal&dateFormat=iso", 2),
        SCORES("scores", "daysFrom=3&dateFormat=iso", 2);

        final String path;
        final String query;
        final int cost;

        Endpoint(String path, String query, int cost) {
            this.path = path;
            this.query = query;
            this.cost = cost;
        }
    }

    /** Margen razonable de una casa. Fuera de este rango, la cuota es un error o un mercado sin dinero. */
    private static final double MIN_BOOK = 0.97;
    private static final double MAX_BOOK = 1.20;
    private static final List<Double> LINES = List.of(1.5, 2.5, 3.5);
    private static final String BASE = "https://api.the-odds-api.com/v4/sports/soccer_mexico_ligamx/";

    private final HttpFetcher http;
    private final String key;
    private final CreditBudget budget;
    private final TeamResolver teams;
    private final String base;

    public OddsApiClient(HttpFetcher http, String key, CreditBudget budget, TeamResolver teams) {
        this(http, key, budget, teams, BASE);
    }

    OddsApiClient(HttpFetcher http, String key, CreditBudget budget, TeamResolver teams, String base) {
        this.http = http;
        this.key = key;
        this.budget = budget;
        this.teams = teams;
        this.base = base;
    }

    public List<Event> events() throws IOException { return parseEvents(call(Endpoint.EVENTS)); }

    public List<EventOdds> odds() throws IOException { return parseOdds(call(Endpoint.ODDS)); }

    public List<Score> scores() throws IOException { return parseScores(call(Endpoint.SCORES)); }

    private JsonNode call(Endpoint e) throws IOException {
        if (e.cost > 0) {
            if (!budget.canSpend(e.cost)) {
                throw new IOException(budget.known() ? "Límite de créditos alcanzado"
                        : "Primero hay que consultar los créditos disponibles (/events)");
            }
            budget.reserve(e.cost);
        }
        URI uri = URI.create(base + e.path + "?" + e.query + "&apiKey=" + key);
        // Las consultas con costo no se reintentan: cada intento podría cobrarse.
        HttpFetcher.Response r = http.get(uri, e.cost > 0 ? 1 : 3);
        budget.update(r.headers());
        JsonNode root = Json.MAPPER.readTree(r.body());
        if (!root.isArray()) throw new IOException("Respuesta inesperada de The Odds API en /" + e.path);
        return root;
    }

    private record Base(String id, Instant kickoff, String home, String away) {}

    /** Devuelve null si no se reconocen los equipos o la fecha no es válida. */
    private Base base(JsonNode n) {
        try {
            Instant k = Instant.parse(n.path("commence_time").asText());
            String h = teams.resolve(n.path("home_team").asText(), KickoffNormalizer.mexicoDate(k));
            String a = teams.resolve(n.path("away_team").asText(), KickoffNormalizer.mexicoDate(k));
            return h == null || a == null ? null : new Base(n.path("id").asText(), k, h, a);
        } catch (DateTimeException e) {
            return null;
        }
    }

    List<Event> parseEvents(JsonNode root) {
        List<Event> out = new ArrayList<>();
        for (JsonNode n : root) {
            Base b = base(n);
            if (b != null) out.add(new Event(b.id, b.kickoff, b.home, b.away));
        }
        return out;
    }

    List<Score> parseScores(JsonNode root) {
        List<Score> out = new ArrayList<>();
        for (JsonNode n : root) {
            Base b = base(n);
            if (b == null || !n.path("completed").asBoolean(false)) continue;
            Integer h = null;
            Integer a = null;
            for (JsonNode s : n.path("scores")) {
                String value = s.path("score").asText("");
                if (!value.matches("\\d{1,2}")) continue;
                if (s.path("name").asText().equals(n.path("home_team").asText())) h = Integer.valueOf(value);
                if (s.path("name").asText().equals(n.path("away_team").asText())) a = Integer.valueOf(value);
            }
            if (h != null && a != null) out.add(new Score(b.id, b.kickoff, b.home, b.away, h, a));
        }
        return out;
    }

    List<EventOdds> parseOdds(JsonNode root) {
        List<EventOdds> out = new ArrayList<>();
        for (JsonNode n : root) {
            Base b = base(n);
            if (b != null) out.add(eventOdds(n, b));
        }
        return out;
    }

    private record Price(double a, double b, double c, String book) {}

    private static EventOdds eventOdds(JsonNode n, Base b) {
        String home = n.path("home_team").asText();
        String away = n.path("away_team").asText();
        List<Price> h2h = new ArrayList<>();
        Map<Double, List<Price>> totals = new TreeMap<>();
        Instant oldest = null;
        for (JsonNode book : n.path("bookmakers")) {
            String title = book.path("title").asText();
            for (JsonNode m : book.path("markets")) {
                boolean used = false;
                // Solo "h2h" exacto: "h2h_lay" es para apostar en contra.
                if (m.path("key").asText().equals("h2h")) {
                    double h = 0;
                    double d = 0;
                    double a = 0;
                    for (JsonNode o : m.path("outcomes")) {
                        String name = o.path("name").asText();
                        double price = o.path("price").asDouble(0);
                        if (name.equals(home)) h = price;
                        else if (name.equals(away)) a = price;
                        else if (name.equals("Draw")) d = price;
                    }
                    if (sane(h, d, a)) {
                        h2h.add(new Price(h, d, a, title));
                        used = true;
                    }
                } else if (m.path("key").asText().equals("totals")) {
                    used = addTotals(m, title, totals);
                }
                if (used) {
                    Instant t = instant(m.path("last_update").asText(""));
                    // Sin hora de actualización no se puede saber si la cuota sigue vigente.
                    Instant value = t == null ? Instant.EPOCH : t;
                    if (oldest == null || value.isBefore(oldest)) oldest = value;
                }
            }
        }
        boolean enough = h2h.size() >= LiveData.MIN_BOOKMAKERS;
        Odds average = enough ? Odds.of(mean(h2h, 0), mean(h2h, 1), mean(h2h, 2)) : null;
        List<Best> best = enough ? List.of(best(h2h, 0), best(h2h, 1), best(h2h, 2)) : List.of();
        List<Total> lines = new ArrayList<>();
        totals.forEach((line, p) -> {
            if (p.size() >= LiveData.MIN_BOOKMAKERS) {
                lines.add(new Total(line, mean(p, 0), mean(p, 1), best(p, 0), best(p, 1), p.size()));
            }
        });
        return new EventOdds(b.id, b.kickoff, b.home, b.away, average, best, h2h.size(), lines, oldest);
    }

    private static boolean addTotals(JsonNode market, String title, Map<Double, List<Price>> totals) {
        Map<Double, double[]> byLine = new TreeMap<>();
        for (JsonNode o : market.path("outcomes")) {
            double line = o.path("point").asDouble(-1);
            // Las líneas 2.0, 2.25 o 3.0 pueden devolver la apuesta: no son comparables.
            if (!LINES.contains(line)) continue;
            int side = o.path("name").asText().equals("Over") ? 0 : o.path("name").asText().equals("Under") ? 1 : -1;
            if (side >= 0) byLine.computeIfAbsent(line, k -> new double[2])[side] = o.path("price").asDouble(0);
        }
        boolean used = false;
        for (var e : byLine.entrySet()) {
            double[] v = e.getValue();
            if (sane(v[0], v[1])) {
                totals.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(new Price(v[0], v[1], 0, title));
                used = true;
            }
        }
        return used;
    }

    /** Descarta cuotas faltantes o con un margen imposible (por ejemplo, 1.04 / 1.01 / 1.04). */
    private static boolean sane(double... odds) {
        double s = 0;
        for (double o : odds) {
            if (!(o > 1)) return false;
            s += 1 / o;
        }
        return s >= MIN_BOOK && s <= MAX_BOOK;
    }

    private static double value(Price p, int i) { return i == 0 ? p.a : i == 1 ? p.b : p.c; }

    private static double mean(List<Price> l, int i) {
        return l.stream().mapToDouble(p -> value(p, i)).average().orElseThrow();
    }

    private static Best best(List<Price> l, int i) {
        Price top = l.get(0);
        for (Price p : l) if (value(p, i) > value(top, i)) top = p;
        return new Best(value(top, i), top.book);
    }

    private static Instant instant(String s) {
        try {
            return Instant.parse(s);
        } catch (DateTimeException e) {
            return null;
        }
    }
}
