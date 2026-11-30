package mx.ligamx.predictor.model;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import mx.ligamx.predictor.domain.Match;
import org.apache.commons.math3.analysis.MultivariateFunction;
import org.apache.commons.math3.analysis.MultivariateVectorFunction;
import org.apache.commons.math3.optim.InitialGuess;
import org.apache.commons.math3.optim.MaxEval;
import org.apache.commons.math3.optim.MaxIter;
import org.apache.commons.math3.optim.SimpleValueChecker;
import org.apache.commons.math3.optim.nonlinear.scalar.GoalType;
import org.apache.commons.math3.optim.nonlinear.scalar.ObjectiveFunction;
import org.apache.commons.math3.optim.nonlinear.scalar.ObjectiveFunctionGradient;
import org.apache.commons.math3.optim.nonlinear.scalar.gradient.NonLinearConjugateGradientOptimizer;
import org.apache.commons.math3.optim.univariate.BrentOptimizer;
import org.apache.commons.math3.optim.univariate.SearchInterval;
import org.apache.commons.math3.optim.univariate.UnivariateObjectiveFunction;

/**
 * Dixon-Coles con estimación MAP. Goles del local ~ Poisson(exp(base + localía + localía del equipo + ataque local
 * − defensa visitante)). Los priors gaussianos acercan al promedio a los equipos con pocos datos, y los partidos
 * antiguos pesan menos. Primero se ajusta la parte de Poisson (cóncava) y después rho, en una dimensión.
 */
public final class DixonColesModel {
    /**
     * @param halfLifeDays días en los que el peso de un partido baja a la mitad
     * @param teamSd       desviación del prior de ataque y defensa
     * @param homeSd       desviación del prior de la localía de cada equipo
     */
    public record Config(double halfLifeDays, double teamSd, double homeSd) {
        public static final Config DEFAULT = new Config(400, 0.25, 0.08);
    }

    private static final double MAX_AGE_HALF_LIVES = 5;
    /** Prior de un equipo sin partidos: ligeramente por debajo del promedio. */
    private static final double NEWCOMER = -0.08;

    /** Parámetros guardables en JSON. */
    public record Params(double base, double home, double rho, Map<String, double[]> teams) {}

    private final Params params;

    public DixonColesModel(Params params) { this.params = params; }

    public Params params() { return params; }

    /**
     * Usa solo partidos anteriores a {@code date}.
     *
     * @param warm solución previa para acelerar el ajuste (puede ser null); no cambia el óptimo
     */
    public static DixonColesModel fit(List<Match> history, LocalDate date, Config cfg, DixonColesModel warm) {
        double maxAge = cfg.halfLifeDays * MAX_AGE_HALF_LIVES;
        List<Match> used = new ArrayList<>();
        for (Match m : history) {
            if (m.date().isBefore(date) && ChronoUnit.DAYS.between(m.date(), date) <= maxAge) used.add(m);
        }
        if (used.isEmpty()) throw new IllegalArgumentException("Dixon-Coles necesita partidos anteriores a " + date);
        Map<String, Integer> idx = new TreeMap<>();
        for (Match m : used) {
            idx.putIfAbsent(m.home(), 0);
            idx.putIfAbsent(m.away(), 0);
        }
        int n = 0;
        for (var e : idx.entrySet()) e.setValue(n++);
        int teams = n;
        int size = used.size();
        int[] h = new int[size];
        int[] a = new int[size];
        int[] hg = new int[size];
        int[] ag = new int[size];
        double[] w = new double[size];
        for (int k = 0; k < size; k++) {
            Match m = used.get(k);
            h[k] = idx.get(m.home());
            a[k] = idx.get(m.away());
            hg[k] = m.homeGoals();
            ag[k] = m.awayGoals();
            w[k] = Math.pow(0.5, ChronoUnit.DAYS.between(m.date(), date) / cfg.halfLifeDays);
        }
        // Parámetros: 0 = base, 1 = localía, y por equipo: ataque, defensa y localía propia.
        int dim = 2 + 3 * teams;
        double pt = 1 / (cfg.teamSd * cfg.teamSd);
        double ph = 1 / (cfg.homeSd * cfg.homeSd);

        MultivariateFunction objective = x -> {
            double v = 0;
            for (int k = 0; k < size; k++) {
                double l = x[0] + x[1] + x[2 + 3 * h[k]] - x[3 + 3 * a[k]] + x[4 + 3 * h[k]];
                double u = x[0] + x[2 + 3 * a[k]] - x[3 + 3 * h[k]];
                v += w[k] * (hg[k] * l - Math.exp(l) + ag[k] * u - Math.exp(u));
            }
            for (int t = 0; t < teams; t++) {
                v -= 0.5 * pt * (sq(x[2 + 3 * t]) + sq(x[3 + 3 * t])) + 0.5 * ph * sq(x[4 + 3 * t]);
            }
            return v - 0.5 * (sq(x[0]) + sq(x[1]));
        };
        MultivariateVectorFunction gradient = x -> {
            double[] g = new double[dim];
            for (int k = 0; k < size; k++) {
                int ih = 2 + 3 * h[k];
                int ia = 2 + 3 * a[k];
                double dl = w[k] * (hg[k] - Math.exp(x[0] + x[1] + x[ih] - x[ia + 1] + x[ih + 2]));
                double du = w[k] * (ag[k] - Math.exp(x[0] + x[ia] - x[ih + 1]));
                g[0] += dl + du;
                g[1] += dl;
                g[ih] += dl;
                g[ih + 1] -= du;
                g[ih + 2] += dl;
                g[ia] += du;
                g[ia + 1] -= dl;
            }
            for (int t = 0; t < teams; t++) {
                g[2 + 3 * t] -= pt * x[2 + 3 * t];
                g[3 + 3 * t] -= pt * x[3 + 3 * t];
                g[4 + 3 * t] -= ph * x[4 + 3 * t];
            }
            g[0] -= x[0];
            g[1] -= x[1];
            return g;
        };

        double[] start = new double[dim];
        start[0] = 0.15;
        start[1] = 0.25;
        if (warm != null) {
            start[0] = warm.params.base;
            start[1] = warm.params.home;
            for (var e : idx.entrySet()) {
                double[] t = warm.params.teams.get(e.getKey());
                if (t != null) System.arraycopy(t, 0, start, 2 + 3 * e.getValue(), 3);
            }
        }
        double[] x = new NonLinearConjugateGradientOptimizer(
                NonLinearConjugateGradientOptimizer.Formula.POLAK_RIBIERE, new SimpleValueChecker(1e-10, 1e-7))
                .optimize(new MaxEval(20_000), new MaxIter(5_000), GoalType.MAXIMIZE, new InitialGuess(start),
                        new ObjectiveFunction(objective), new ObjectiveFunctionGradient(gradient)).getPoint();

        double[] lam = new double[size];
        double[] mu = new double[size];
        for (int k = 0; k < size; k++) {
            lam[k] = Math.exp(x[0] + x[1] + x[2 + 3 * h[k]] - x[3 + 3 * a[k]] + x[4 + 3 * h[k]]);
            mu[k] = Math.exp(x[0] + x[2 + 3 * a[k]] - x[3 + 3 * h[k]]);
        }
        double rho = new BrentOptimizer(1e-6, 1e-8).optimize(new MaxEval(200), GoalType.MAXIMIZE,
                new SearchInterval(-0.2, 0.2), new UnivariateObjectiveFunction(r -> {
                    double v = -0.5 * sq(r / 0.1);
                    for (int k = 0; k < size; k++) {
                        if (hg[k] <= 1 && ag[k] <= 1) {
                            v += w[k] * Math.log(ScoreMatrix.tau(hg[k], ag[k], lam[k], mu[k], r));
                        }
                    }
                    return v;
                })).getPoint();

        Map<String, double[]> byTeam = new TreeMap<>();
        idx.forEach((team, i) -> byTeam.put(team, Arrays.copyOfRange(x, 2 + 3 * i, 5 + 3 * i)));
        return new DixonColesModel(new Params(x[0], x[1], rho, byTeam));
    }

    private static double sq(double v) { return v * v; }

    private double[] team(String id) {
        double[] t = params.teams.get(id);
        return t != null ? t : new double[] {NEWCOMER, NEWCOMER, 0};
    }

    /** Goles esperados {local, visitante}. */
    public double[] rates(String home, String away) {
        double[] h = team(home);
        double[] a = team(away);
        return new double[] {Math.exp(params.base + params.home + h[0] - a[1] + h[2]),
            Math.exp(params.base + a[0] - h[1])};
    }

    public ScoreMatrix matrix(String home, String away) {
        double[] r = rates(home, away);
        return ScoreMatrix.dixonColes(r[0], r[1], params.rho);
    }
}
