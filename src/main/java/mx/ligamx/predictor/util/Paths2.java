package mx.ligamx.predictor.util;

import java.nio.file.Path;

/** Rutas del proyecto. La raíz se puede cambiar con -Dligamx.home. */
public record Paths2(Path root) {
    public static Paths2 fromSystem() {
        return new Paths2(Path.of(System.getProperty("ligamx.home", ".")).toAbsolutePath().normalize());
    }
    public Path config() { return root.resolve("config"); }
    public Path raw() { return root.resolve("data/raw"); }
    public Path processed() { return root.resolve("data/processed"); }
    public Path live() { return root.resolve("data/live"); }
    public Path picks() { return root.resolve("data/picks"); }
    public Path models() { return root.resolve("models"); }
    public Path reports() { return root.resolve("reports"); }
}
