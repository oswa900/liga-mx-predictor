package mx.ligamx.predictor.live;

import java.io.IOException;
import java.net.http.HttpHeaders;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.OptionalInt;
import mx.ligamx.predictor.util.Files2;
import mx.ligamx.predictor.util.Json;

/** Control de créditos del plan gratis. Se basa en los encabezados de la API. */
public class CreditBudget {
    public static final int LIMIT = 450;

    public record State(int used, int remaining, Instant updatedAt) {}

    private final Path file;
    private final Clock clock;
    private State state;

    public CreditBudget(Path file, Clock clock) throws IOException {
        this.file = file;
        this.clock = clock;
        this.state = Files.exists(file) ? Json.MAPPER.readValue(file.toFile(), State.class) : null;
    }

    /**
     * Sin datos de este mes no se permite gastar: primero hay que hacer una consulta gratuita
     * para conocer el consumo real.
     */
    public synchronized boolean canSpend(int cost) {
        return known() && state.used() + cost <= LIMIT && state.remaining() >= cost;
    }

    public synchronized boolean known() {
        return state != null && month(state.updatedAt()).equals(month(clock.instant()));
    }

    /** Reserva el costo antes de llamar, por si la respuesta se pierde después de cobrarse. */
    synchronized void reserve(int cost) throws IOException {
        if (!canSpend(cost)) throw new IOException("Límite de créditos alcanzado");
        save(new State(state.used() + cost, state.remaining() - cost, clock.instant()));
    }

    synchronized void update(HttpHeaders h) throws IOException {
        OptionalInt used = header(h, "x-requests-used");
        OptionalInt remaining = header(h, "x-requests-remaining");
        if (used.isPresent() && remaining.isPresent()) {
            save(new State(used.getAsInt(), remaining.getAsInt(), clock.instant()));
        }
    }

    public synchronized State state() { return state; }

    private void save(State s) throws IOException {
        state = s;
        Files2.writeAtomic(file, Json.MAPPER.writeValueAsBytes(s));
    }

    private static OptionalInt header(HttpHeaders h, String name) {
        try {
            return h.firstValue(name).map(v -> OptionalInt.of((int) Double.parseDouble(v))).orElse(OptionalInt.empty());
        } catch (NumberFormatException e) {
            return OptionalInt.empty();
        }
    }

    private static YearMonth month(Instant i) { return YearMonth.from(i.atZone(ZoneOffset.UTC)); }
}
