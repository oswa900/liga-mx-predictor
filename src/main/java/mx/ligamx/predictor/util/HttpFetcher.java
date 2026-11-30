package mx.ligamx.predictor.util;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.OptionalLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** GET con reintentos. Los mensajes nunca incluyen la query, porque puede contener la clave de la API. */
public class HttpFetcher {
    private static final Logger LOG = LoggerFactory.getLogger(HttpFetcher.class);
    private static final String USER_AGENT = "LigaMX-Predictor/1.0";

    public record Response(int status, byte[] body, HttpHeaders headers) {}

    /** Permite probar las esperas sin esperar de verdad. */
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    public static class HttpException extends IOException {
        private final int status;

        public HttpException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() { return status; }
    }

    private final HttpClient client;
    private final Sleeper sleeper;
    private final long baseDelayMillis;

    public HttpFetcher() { this(Thread::sleep, 5_000); }

    public HttpFetcher(Sleeper sleeper, long baseDelayMillis) {
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        this.sleeper = sleeper;
        this.baseDelayMillis = baseDelayMillis;
    }

    public Response get(URI uri, int maxAttempts) throws IOException {
        String safe = safe(uri);
        IOException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            long wait = Math.min(120_000, baseDelayMillis * (1L << (attempt - 1)));
            try {
                HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60))
                        .header("User-Agent", USER_AGENT).GET().build();
                HttpResponse<byte[]> r = client.send(req, HttpResponse.BodyHandlers.ofByteArray());
                if (r.statusCode() == 200) return new Response(200, r.body(), r.headers());
                last = new HttpException(r.statusCode(), "HTTP " + r.statusCode() + " en " + safe);
                if (r.statusCode() != 429 && r.statusCode() < 500) throw last;
                wait = Math.max(wait, retryAfterMillis(r.headers()));
            } catch (HttpException e) {
                throw e;
            } catch (IOException e) {
                // Sin la causa original: su texto podría incluir la URL completa.
                last = new IOException("Fallo de red (" + e.getClass().getSimpleName() + ") en " + safe);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Descarga interrumpida: " + safe);
            }
            if (attempt < maxAttempts) pause(wait, safe, last);
        }
        throw last;
    }

    private void pause(long millis, String safe, IOException why) throws IOException {
        LOG.warn("{}; nuevo intento en {} s", why.getMessage(), millis / 1000);
        try {
            sleeper.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Espera interrumpida: " + safe);
        }
    }

    /** Respeta Retry-After; el máximo evita bloquear el programa por horas. */
    static long retryAfterMillis(HttpHeaders h) {
        try {
            OptionalLong s = h.firstValueAsLong("Retry-After");
            return s.isPresent() ? Math.min(600, Math.max(0, s.getAsLong())) * 1000 : 0;
        } catch (NumberFormatException e) {
            return 60_000; // Retry-After con formato de fecha
        }
    }

    public static String safe(URI uri) {
        return uri.getScheme() + "://" + uri.getAuthority() + uri.getPath();
    }
}
