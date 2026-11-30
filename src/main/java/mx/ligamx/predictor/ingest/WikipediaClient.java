package mx.ligamx.predictor.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.ligamx.predictor.util.HttpFetcher;
import mx.ligamx.predictor.util.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fuente B: API de MediaWiki. Primero consulta las revisiones y solo descarga lo que cambió,
 * con un máximo de 4 artículos por petición.
 */
public class WikipediaClient {
    public static final String PREFIX = "wikipedia/";
    private static final Logger LOG = LoggerFactory.getLogger(WikipediaClient.class);
    private static final String API = "https://es.wikipedia.org/w/api.php"
            + "?action=query&format=json&formatversion=2&redirects=1&maxlag=5&prop=revisions&rvslots=main";
    private static final int BATCH = 4;

    private final HttpFetcher http;
    private final RawStore store;
    private final HttpFetcher.Sleeper sleeper;

    public WikipediaClient(HttpFetcher http, RawStore store, HttpFetcher.Sleeper sleeper) {
        this.http = http;
        this.store = store;
        this.sleeper = sleeper;
    }

    public record Result(int changed, List<String> missing) {}

    /** Clave local (por ejemplo, 2019-A) y título del artículo, desde el Apertura 2019. */
    public static Map<String, String> tournaments(int lastYear) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int y = 2019; y <= lastYear; y++) {
            if (y > 2019) m.put(y + "-C", "Torneo Clausura " + y + " (México)");
            m.put(y + "-A", "Torneo Apertura " + y + " (México)");
        }
        return m;
    }

    public static String fileName(String key) { return PREFIX + key + ".wiki"; }

    public Result download(Map<String, String> tournaments) throws IOException {
        Map<String, JsonNode> latest = query(new ArrayList<>(tournaments.values()), "ids");
        List<String> missing = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        for (var t : tournaments.entrySet()) {
            JsonNode page = latest.get(t.getValue());
            if (page == null) {
                missing.add(t.getValue());
                continue;
            }
            String rev = page.path("revisions").path(0).path("revid").asText();
            String name = fileName(t.getKey());
            boolean same = store.has(name) && store.entry(name).map(e -> rev.equals(e.version())).orElse(false);
            if (!same) pending.add(t.getKey());
        }
        int changed = 0;
        for (int i = 0; i < pending.size(); i += BATCH) {
            pause();
            List<String> keys = pending.subList(i, Math.min(pending.size(), i + BATCH));
            Map<String, JsonNode> pages = query(keys.stream().map(tournaments::get).toList(), "ids|content");
            for (String key : keys) {
                JsonNode page = pages.get(tournaments.get(key));
                if (page == null) throw new IOException("Wikipedia no devolvió el artículo " + key);
                JsonNode rev = page.path("revisions").path(0);
                String text = rev.path("slots").path("main").path("content").asText("");
                if (text.isEmpty()) throw new IOException("Wikipedia no devolvió contenido para " + key);
                String id = rev.path("revid").asText();
                if (store.save(fileName(key), text.getBytes(StandardCharsets.UTF_8),
                        "https://es.wikipedia.org/w/index.php?oldid=" + id, id)) {
                    changed++;
                }
            }
            LOG.info("Wikipedia: {}/{} artículos", Math.min(pending.size(), i + BATCH), pending.size());
        }
        return new Result(changed, missing);
    }

    /** Páginas existentes, indexadas por el título pedido (resuelve normalizaciones y redirecciones). */
    private Map<String, JsonNode> query(List<String> titles, String rvprop) throws IOException {
        String base = API + "&rvprop=" + enc(rvprop) + "&titles=" + enc(String.join("|", titles));
        Map<String, String> alias = new HashMap<>();
        Map<String, JsonNode> byTitle = new HashMap<>();
        String cont = "";
        for (int guard = 0; guard < 20; guard++) {
            JsonNode root = call(URI.create(base + cont));
            JsonNode q = root.path("query");
            q.path("normalized").forEach(n -> alias.put(n.path("from").asText(), n.path("to").asText()));
            q.path("redirects").forEach(n -> alias.put(n.path("from").asText(), n.path("to").asText()));
            for (JsonNode p : q.path("pages")) {
                if (!p.path("missing").asBoolean(false) && !p.path("revisions").isEmpty()) {
                    byTitle.put(p.path("title").asText(), p);
                }
            }
            if (!root.has("continue")) break;
            StringBuilder sb = new StringBuilder();
            root.get("continue").fields().forEachRemaining(
                    f -> sb.append('&').append(enc(f.getKey())).append('=').append(enc(f.getValue().asText())));
            cont = sb.toString();
            pause();
        }
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (String t : titles) {
            String r = t;
            for (int hops = 0; hops < 4 && alias.containsKey(r); hops++) r = alias.get(r);
            if (byTitle.containsKey(r)) out.put(t, byTitle.get(r));
        }
        return out;
    }

    private JsonNode call(URI uri) throws IOException {
        for (int attempt = 1; ; attempt++) {
            JsonNode root = Json.MAPPER.readTree(http.get(uri, 6).body());
            if (!root.has("error")) return root;
            String code = root.path("error").path("code").asText();
            if (!(code.equals("maxlag") || code.equals("ratelimited")) || attempt >= 5) {
                throw new IOException("Wikipedia respondió con error: " + code);
            }
            LOG.warn("Wikipedia pide esperar ({})", code);
            for (int i = 0; i < attempt * 3; i++) pause();
        }
    }

    private void pause() throws IOException {
        try {
            sleeper.sleep(3_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Descarga interrumpida");
        }
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
}
