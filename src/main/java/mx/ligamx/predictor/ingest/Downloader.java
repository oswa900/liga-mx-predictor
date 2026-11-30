package mx.ligamx.predictor.ingest;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import mx.ligamx.predictor.util.HttpFetcher;

/** Descarga A, B, D y E. Si una fuente falla, las demás continúan y se conservan sus datos anteriores. */
public class Downloader {
    private final HttpFetcher http;
    private final RawStore store;

    public Downloader(HttpFetcher http, RawStore store) {
        this.http = http;
        this.store = store;
    }

    private interface Job {
        String run() throws IOException;
    }

    public record Status(boolean ok, String detail) {}

    public Map<String, Status> downloadAll() {
        Map<String, Status> out = new LinkedHashMap<>();
        FootballDataClient fd = new FootballDataClient(http, store);
        run(out, "football-data (resultados)", () -> fd.downloadResults() ? "actualizado" : "sin cambios");
        run(out, "football-data (próximos)", () -> fd.downloadFixtures() ? "actualizado" : "sin cambios");
        run(out, "openfootball",
                () -> new OpenFootballClient(http, store).download() + " archivos nuevos o cambiados");
        run(out, "Wikipedia", () -> {
            int year = LocalDate.now(ZoneId.of("America/Mexico_City")).getYear();
            WikipediaClient.Result r = new WikipediaClient(http, store, Thread::sleep)
                    .download(WikipediaClient.tournaments(year + 1));
            return r.changed() + " artículos nuevos o cambiados; aún no existen: " + r.missing();
        });
        return out;
    }

    private static void run(Map<String, Status> out, String name, Job job) {
        try {
            out.put(name, new Status(true, job.run()));
        } catch (IOException | RuntimeException e) {
            out.put(name, new Status(false, e.getMessage()));
        }
    }
}
