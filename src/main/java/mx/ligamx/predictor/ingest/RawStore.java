package mx.ligamx.predictor.ingest;

import com.fasterxml.jackson.core.type.TypeReference;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import mx.ligamx.predictor.util.Files2;
import mx.ligamx.predictor.util.Json;

/** Guarda los originales con su procedencia. Si un archivo cambia, archiva la versión anterior. */
public class RawStore {
    public record Entry(String url, Instant fetchedAt, String sha256, String version) {}

    private final Path dir;
    private final TreeMap<String, Entry> manifest;

    public RawStore(Path dir) throws IOException {
        this.dir = dir;
        Path m = dir.resolve("manifest.json");
        this.manifest = Files.exists(m)
                ? Json.MAPPER.readValue(m.toFile(), new TypeReference<TreeMap<String, Entry>>() {})
                : new TreeMap<>();
    }

    /** Devuelve true si el contenido es nuevo o cambió. */
    public synchronized boolean save(String name, byte[] data, String url, String version) throws IOException {
        String sha = Files2.sha256(data);
        Entry old = manifest.get(name);
        Path target = dir.resolve(name);
        boolean changed = old == null || !old.sha256().equals(sha) || !Files.exists(target);
        if (changed) {
            if (old != null && Files.exists(target)) {
                String flat = name.replace('/', '_');
                Files2.writeAtomic(dir.resolve("archive").resolve(old.sha256().substring(0, 12) + "-" + flat),
                        Files.readAllBytes(target));
            }
            Files2.writeAtomic(target, data);
        }
        manifest.put(name, new Entry(url, Instant.now(), sha, version));
        Files2.writeAtomic(dir.resolve("manifest.json"), Json.MAPPER.writeValueAsBytes(manifest));
        return changed;
    }

    public Optional<Entry> entry(String name) { return Optional.ofNullable(manifest.get(name)); }

    public boolean has(String name) {
        return manifest.containsKey(name) && Files.exists(dir.resolve(name));
    }

    public String read(String name) throws IOException {
        return Files.readString(dir.resolve(name), StandardCharsets.UTF_8);
    }

    public List<String> names(String prefix) {
        return manifest.keySet().stream().filter(n -> n.startsWith(prefix)).filter(this::has).toList();
    }
}
