package mx.ligamx.predictor.ingest;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import mx.ligamx.predictor.util.HttpFetcher;

/** Fuentes A (historial con cuotas) y D (próximos partidos). */
public class FootballDataClient {
    public static final String RESULTS = "football-data/MEX.csv";
    public static final String FIXTURES = "football-data/new_league_fixtures.csv";

    private final HttpFetcher http;
    private final RawStore store;

    public FootballDataClient(HttpFetcher http, RawStore store) {
        this.http = http;
        this.store = store;
    }

    public boolean downloadResults() throws IOException {
        return download("https://www.football-data.co.uk/new/MEX.csv", RESULTS);
    }

    public boolean downloadFixtures() throws IOException {
        return download("https://www.football-data.co.uk/new_league_fixtures.csv", FIXTURES);
    }

    private boolean download(String url, String name) throws IOException {
        HttpFetcher.Response r = http.get(URI.create(url), 4);
        String head = new String(r.body(), 0, Math.min(200, r.body().length), StandardCharsets.UTF_8);
        // Una página de error con código 200 no debe reemplazar los datos válidos.
        if (!head.contains("Country,League")) throw new IOException("Contenido inesperado en " + name);
        return store.save(name, r.body(), url, r.headers().firstValue("Last-Modified").orElse(null));
    }
}
