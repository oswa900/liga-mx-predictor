package mx.ligamx.predictor.automation;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import mx.ligamx.predictor.app.AppService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Actualizaciones mientras la app está abierta. Todo se ejecuta en un solo hilo. */
public class UpdateScheduler implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(UpdateScheduler.class);
    private static final int TICK_MINUTES = 10;
    static final Duration COOLDOWN = Duration.ofMinutes(5);

    private final AppService app;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile Instant lastManual;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "actualizaciones");
        t.setDaemon(true);
        return t;
    });

    public UpdateScheduler(AppService app) { this.app = app; }

    public void start() {
        executor.scheduleWithFixedDelay(() -> run(false), 2, TICK_MINUTES * 60L, TimeUnit.SECONDS);
    }

    public boolean running() { return running.get(); }

    /** "Actualizar ahora". Devuelve un mensaje si no se puede iniciar; null si se inició. */
    public synchronized String request() {
        if (running.get()) return "Ya hay una actualización en curso";
        Instant now = Instant.now();
        if (lastManual != null && Duration.between(lastManual, now).compareTo(COOLDOWN) < 0) {
            long left = COOLDOWN.minus(Duration.between(lastManual, now)).toMinutes() + 1;
            return "Espera " + left + " min para volver a actualizar";
        }
        lastManual = now;
        running.set(true);
        executor.execute(() -> run(true));
        return null;
    }

    private void run(boolean manual) {
        running.set(true);
        try {
            if (manual) {
                if (app.update(true).isEmpty()) LOG.info("Otro proceso está actualizando los datos");
            } else {
                app.tick();
            }
        } catch (IOException | RuntimeException e) {
            // Una excepción sin capturar cancelaría las siguientes ejecuciones.
            LOG.error("La actualización automática falló: {}", e.getMessage());
        } finally {
            running.set(false);
        }
    }

    @Override
    public void close() { executor.shutdownNow(); }
}
