package mx.ligamx.predictor.model;

import java.util.Arrays;
import java.util.List;
import org.apache.commons.math3.analysis.MultivariateFunction;
import org.apache.commons.math3.optim.InitialGuess;
import org.apache.commons.math3.optim.MaxEval;
import org.apache.commons.math3.optim.nonlinear.scalar.GoalType;
import org.apache.commons.math3.optim.nonlinear.scalar.ObjectiveFunction;
import org.apache.commons.math3.optim.nonlinear.scalar.noderiv.NelderMeadSimplex;
import org.apache.commons.math3.optim.nonlinear.scalar.noderiv.SimplexOptimizer;
import org.apache.commons.math3.optim.univariate.BrentOptimizer;
import org.apache.commons.math3.optim.univariate.SearchInterval;
import org.apache.commons.math3.optim.univariate.UnivariateObjectiveFunction;

/** Ensamble, calibración y combinación con el mercado. Se ajustan con predicciones fuera de muestra. */
public final class Blending {
    /** Observaciones ficticias por modelo: evitan que los pesos dependan demasiado de pocos partidos. */
    private static final double PRIOR = 15;

    private Blending() {}

    /**
     * Pesos del promedio de probabilidades (≥ 0, suman 1), por máxima verosimilitud con el algoritmo EM.
     *
     * @param members predicciones por modelo: [modelo][partido][resultado]
     */
    public static double[] fitWeights(List<double[][]> members, int[] y) {
        int k = members.size();
        double[] w = new double[k];
        Arrays.fill(w, 1.0 / k);
        for (int iter = 0; iter < 500; iter++) {
            double[] next = new double[k];
            Arrays.fill(next, PRIOR);
            for (int i = 0; i < y.length; i++) {
                double total = 0;
                for (int m = 0; m < k; m++) total += w[m] * members.get(m)[i][y[i]];
                for (int m = 0; m < k; m++) next[m] += w[m] * members.get(m)[i][y[i]] / total;
            }
            double s = y.length + PRIOR * k;
            for (int m = 0; m < k; m++) w[m] = next[m] / s;
        }
        return w;
    }

    public static double[] pool(double[] weights, List<double[]> predictions) {
        double[] out = new double[3];
        for (int m = 0; m < weights.length; m++) {
            for (int c = 0; c < 3; c++) out[c] += weights[m] * predictions.get(m)[c];
        }
        return normalize(out);
    }

    /** Temperatura que minimiza el log loss: mayor que 1 = el modelo estaba demasiado seguro. */
    public static double fitTemperature(double[][] p, int[] y) {
        return new BrentOptimizer(1e-6, 1e-8).optimize(new MaxEval(200), GoalType.MINIMIZE,
                new SearchInterval(0.4, 3), new UnivariateObjectiveFunction(t -> {
                    double s = 0;
                    for (int i = 0; i < y.length; i++) s -= Math.log(temper(p[i], t)[y[i]]);
                    return s / y.length;
                })).getPoint();
    }

    public static double[] temper(double[] p, double t) {
        double[] out = new double[3];
        for (int c = 0; c < 3; c++) out[c] = Math.pow(p[c], 1 / t);
        return normalize(out);
    }

    /**
     * Regresión logística con coeficientes compartidos sobre los logaritmos de ambas probabilidades:
     * p ∝ modelo^a · mercado^b.
     */
    public static double[] fitMarket(double[][] model, double[][] market, int[] y) {
        MultivariateFunction loss = x -> {
            double s = 0.5 * ((x[0] - 0.3) * (x[0] - 0.3) + (x[1] - 0.7) * (x[1] - 0.7));
            for (int i = 0; i < y.length; i++) s -= Math.log(market(model[i], market[i], x)[y[i]]);
            return s;
        };
        return new SimplexOptimizer(1e-9, 1e-9).optimize(new MaxEval(5000), GoalType.MINIMIZE,
                new InitialGuess(new double[] {0.3, 0.7}), new ObjectiveFunction(loss),
                new NelderMeadSimplex(2, 0.2)).getPoint();
    }

    public static double[] market(double[] model, double[] market, double[] coef) {
        double[] out = new double[3];
        for (int c = 0; c < 3; c++) out[c] = Math.pow(model[c], coef[0]) * Math.pow(market[c], coef[1]);
        return normalize(out);
    }

    private static double[] normalize(double[] p) {
        double s = 0;
        for (int c = 0; c < 3; c++) {
            p[c] = Math.max(1e-6, p[c]);
            s += p[c];
        }
        for (int c = 0; c < 3; c++) p[c] /= s;
        return p;
    }
}
