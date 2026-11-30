package mx.ligamx.predictor.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import mx.ligamx.predictor.util.HttpFetcher;
import mx.ligamx.predictor.util.Json;

/** Fuente E: openfootball/world (CC0). Todos los archivos se leen del mismo commit. */
public class OpenFootballClient {
    public static final String PREFIX = "openfootball/";
    private static final String DIR = "north-america/mexico";
    private static final String API = "https://api.github.com/repos/openfootball/world/";

    private final HttpFetcher http;
    private final RawStore store;

    public OpenFootballClient(HttpFetcher http, RawStore store) {
        this.http = http;
        this.store = store;
    }

    public int download() throws IOException {
        JsonNode commits = Json.MAPPER.readTree(
                http.get(URI.create(API + "commits?per_page=1&path=" + DIR), 3).body());
        String sha = commits.path(0).path("sha").asText("");
        if (!sha.matches("[0-9a-f]{40}")) throw new IOException("openfootball: commit no válido");
        JsonNode files = Json.MAPPER.readTree(
                http.get(URI.create(API + "contents/" + DIR + "?ref=" + sha), 3).body());
        int changed = 0;
        for (JsonNode f : files) {
            String name = f.path("name").asText();
            if (!name.matches("\\d{4}-\\d{2}_mx1\\.txt")) continue;
            String key = PREFIX + name;
            boolean same = store.has(key) && store.entry(key).map(e -> sha.equals(e.version())).orElse(false);
            if (same) continue;
            String url = "https://raw.githubusercontent.com/openfootball/world/" + sha + "/" + DIR + "/" + name;
            byte[] body = http.get(URI.create(url), 3).body();
            if (!new String(body, StandardCharsets.UTF_8).contains("# Matches")) {
                throw new IOException("Contenido inesperado en " + name);
            }
            if (store.save(key, body, url, sha)) changed++;
        }
        return changed;
    }
}
