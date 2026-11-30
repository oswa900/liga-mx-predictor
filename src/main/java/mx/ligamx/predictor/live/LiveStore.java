package mx.ligamx.predictor.live;

import com.fasterxml.jackson.core.type.TypeReference;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.ligamx.predictor.clean.KickoffNormalizer;
import mx.ligamx.predictor.domain.RawMatch;
import mx.ligamx.predictor.domain.Source;
import mx.ligamx.predictor.domain.Stage;
import mx.ligamx.predictor.live.LiveData.Event;
import mx.ligamx.predictor.live.LiveData.EventOdds;
import mx.ligamx.predictor.live.LiveData.Saved;
import mx.ligamx.predictor.live.LiveData.Score;
import mx.ligamx.predictor.util.Files2;
import mx.ligamx.predictor.util.Json;

/** Últimas respuestas válidas de C. Los marcadores se acumulan porque la API solo conserva 3 días. */
public class LiveStore {
    private final Path dir;

    public LiveStore(Path dir) { this.dir = dir; }

    public void saveEvents(List<Event> e, Instant now) throws IOException { write("events.json", new Saved<>(now, e)); }

    public void saveOdds(List<EventOdds> o, Instant now) throws IOException { write("odds.json", new Saved<>(now, o)); }

    public void addScores(List<Score> fresh, Instant now) throws IOException {
        Map<String, Score> all = new LinkedHashMap<>();
        for (Score s : scores().items()) all.put(s.eventId(), s);
        for (Score s : fresh) all.put(s.eventId(), s);
        write("scores.json", new Saved<>(now, new ArrayList<>(all.values())));
    }

    public Saved<Event> events() throws IOException { return read("events.json", new TypeReference<>() {}); }

    public Saved<EventOdds> odds() throws IOException { return read("odds.json", new TypeReference<>() {}); }

    public Saved<Score> scores() throws IOException { return read("scores.json", new TypeReference<>() {}); }

    /** Marcadores de C como fuente para el cruce; por sí solos nunca se aceptan. */
    public List<RawMatch> scoresAsRaw() throws IOException {
        List<RawMatch> out = new ArrayList<>();
        for (Score s : scores().items()) {
            var date = KickoffNormalizer.mexicoDate(s.kickoff());
            String tournament = date.getYear() + (date.getMonthValue() >= 7 ? "-A" : "-C");
            out.add(new RawMatch(Source.C, tournament, date, null, s.kickoff(), s.home(), s.away(), s.homeGoals(),
                    s.awayGoals(), RawMatch.Status.PLAYED, false, Stage.UNKNOWN, null, null, null, null, null));
        }
        return out;
    }

    private void write(String name, Object value) throws IOException {
        Files2.writeAtomic(dir.resolve(name), Json.MAPPER.writeValueAsBytes(value));
    }

    private <T> Saved<T> read(String name, TypeReference<Saved<T>> type) throws IOException {
        Path f = dir.resolve(name);
        return Files.exists(f) ? Json.MAPPER.readValue(f.toFile(), type) : new Saved<>(null, List.of());
    }
}
