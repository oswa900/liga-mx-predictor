# Modelos y evaluación

[Volver al README](../README.md)

- [Qué se predice](#qué-se-predice)
- [Variables](#variables)
- [Modelos](#modelos)
- [Goles y marcadores](#goles-y-marcadores)
- [Validación y prueba](#validación-y-prueba)
- [Resultados](#resultados)
- [Sugerencias](#sugerencias)
- [Limitaciones](#limitaciones)
- [Cómo evaluar cambios](#cómo-evaluar-cambios)

## Qué se predice

El objetivo principal es el resultado **1X2 a 90 minutos más compensación**: victoria local, empate o victoria
visitante. También se calculan los goles esperados, los marcadores y los mercados de goles. No se predice quién avanza
tras una prórroga o penales.

## Variables

Cada predicción usa solo partidos **de fechas anteriores**. Tampoco usa otros partidos del mismo día. `FeatureBuilder`
hace el mismo cálculo para entrenar y para predecir.

Hay 63 variables, agrupadas por el inicio de su nombre:

| Nombre | Variables |
|---|---|
| `elo_` | Elo de cada equipo y su diferencia |
| `dc_` | Goles esperados por Dixon-Coles y la relación entre ganar y empatar |
| `stage_` | Liguilla, play-in, ida, vuelta y ventaja global antes de la vuelta |
| `form_` | Puntos y goles de los últimos 5, 10 y 20 partidos; diferencia de goles con más peso a lo reciente; porterías en cero, empates, más de 2.5 goles, ambos anotan y rendimiento frente a lo esperado por Elo |
| `venue_` | Rendimiento reciente del local en casa y del visitante fuera |
| `table_` | Puntos por partido, diferencia de posiciones, jornada y tipo de torneo |
| `rest_` | Días desde el último partido de liga y partidos en los últimos 14 días. El descanso tiene un máximo de 21 días |
| `h2h_` | Enfrentamientos recientes, ajustados hacia cero porque son pocos |
| `history_` | Cantidad de partidos anteriores de cada equipo |
| `extra_` | Promedios anteriores de asistencia y tarjetas |

Se compararon cuatro conjuntos de variables, cada uno más amplio que el anterior:

| Conjunto | Incluye |
|---|---|
| `strength` | `elo_`, `dc_` y `stage_` (12 variables) |
| `form` | `strength`, `form_` y `venue_` |
| `full` | Todas, excepto `extra_` |
| `full_extra` | Todas |

El modelo "Elo + logística" solo usa la diferencia de Elo.

La imputación, el escalado y los rangos se calculan **solo con el entrenamiento de cada evaluación**:

- **Datos faltantes:** se usa la mediana. Si en el entrenamiento faltaba algún valor de esa variable, también se agrega
  una marca que indica si falta.
- **Naive Bayes:** cada variable se divide en un máximo de cinco rangos y se convierte en columnas 0/1. Los datos
  faltantes tienen su propia categoría.
- **Demás modelos de Tribuo:** las variables se estandarizan.

**El estadio no se usa.** Tampoco lesiones, alineaciones, xG, árbitro, clima, viajes, altitud, cambios de técnico ni
restricciones de público. La asistencia y las tarjetas del partido que se predice tampoco se usan.

## Modelos

| Modelo | Cómo funciona | Implementación |
|---|---|---|
| **Frecuencia histórica** | Da siempre los porcentajes habituales de local, empate y visitante. Es la referencia mínima | Propia |
| **Elo + logística** | La fuerza de cada equipo cambia con sus resultados. Una regresión convierte la diferencia en probabilidades | Elo propio y Tribuo |
| **Dixon-Coles MAP** | Estima ataque, defensa y localía para calcular la probabilidad de cada marcador | Propia, con optimizadores de Commons Math |
| **Naive Bayes multinomial** | Aplica Bayes y supone que las variables son independientes entre sí | Tribuo |
| **Regresión logística multinomial** | Asigna pesos a las variables y los convierte en tres probabilidades. **Es el modelo elegido** | Tribuo, con SGD y AdaGrad |
| **KNN** | Busca los partidos anteriores más parecidos | Tribuo |
| **Random Forest** | Promedia las probabilidades de 200 árboles | Tribuo |
| **XGBoost** | Agrega árboles pequeños que corrigen los errores de los anteriores | Tribuo y XGBoost |
| **Ensamble** | Promedia los ocho modelos con pesos positivos que suman 1 | Propia |

### Por qué falla Naive Bayes

Naive Bayes parte de esta relación:

```text
P(resultado | variables) ∝ P(resultado) × P(variable₁ | resultado) × P(variable₂ | resultado) × …
```

Aquí muchas variables están relacionadas. Por ejemplo, Elo y forma dependen de algunos de los mismos resultados. Al
tratarlas como independientes, el modelo puede contar información parecida más de una vez y confiarse demasiado. Esto
encaja con lo que pasó en validación: su log loss fue de 1.1981 antes de calibrar y de 1.0101 después.

### Elo

- **Inicio:** los equipos nuevos empiezan con 1450 puntos, por debajo de la referencia de 1500.
- **Localía:** el local recibe 70 puntos al calcular el resultado esperado.
- **Actualización:** `K = 20`, multiplicado por `1 + ln(diferencia de goles)`. Para un empate o una victoria por un gol,
  el multiplicador es 1.
- **Ausencias:** después de 300 días sin jugar, el Elo se acerca a 1450. La distancia se reduce a la mitad cada 730 días.

### Dixon-Coles

Los goles de cada equipo siguen una distribución de Poisson:

```text
goles esperados del local     = exp(base + localía + localía propia + ataque local − defensa visitante)
goles esperados del visitante = exp(base + ataque visitante − defensa local)
```

El parámetro `rho` corrige la probabilidad de 0-0, 1-0, 0-1 y 1-1. La estimación **MAP** usa *priors* bayesianos
gaussianos, que acercan a cero los valores propios de los equipos con pocos datos. Un partido pierde la mitad de su peso
cada cierto número de días. Primero se ajusta la parte de Poisson y después `rho`.

La validación eligió una vida media de **180 días** y `teamSd = 0.50`. `homeSd` quedó fijo en 0.08.

### Antigüedad de los datos

En Tribuo, Naive Bayes, la regresión logística y XGBoost admiten pesos por antigüedad. **KNN y Random Forest los
ignoran**, así que para ellos se compararon periodos de 4 años, 7 años y todo el historial. La frecuencia histórica
calcula sus porcentajes con los mismos pesos.

Para los modelos que aplican pesos, se comparó:

- Los últimos 7 años, sin pesos.
- Todo el historial desde 2012, con pesos que bajan a la mitad cada 2 o 4 años.

Los partidos de 2010-12 no son ejemplos de entrenamiento de estos modelos, pero inicializan el historial con el que se
calculan Elo y forma. Dixon-Coles solo usa partidos con una antigüedad máxima de cinco vidas medias. Con 180 días, son
900 días.

### Probabilidades

- **Suavizado:** la predicción de los modelos de Tribuo se mezcla con la frecuencia del entrenamiento para evitar
  probabilidades de 0. La mezcla es del 5% en KNN y Random Forest, y del 1% en los demás.
- **Calibración:** una temperatura ajusta la confianza del modelo. La del modelo elegido es 0.8895. Al ser menor que 1,
  hace más extremas las probabilidades.
- **Ensamble:** sus pesos se ajustan con máxima verosimilitud (algoritmo EM). Un *prior* evita que dependan demasiado de
  pocos partidos.

### Modelo elegido

Regresión logística con el conjunto `strength`, los últimos 7 años sin pesos, una tasa de aprendizaje de 0.1 y 30
épocas.

### Versión con cuotas

Combina las probabilidades del modelo y las del mercado, sin el margen de las casas:

```text
P ∝ P_modelo^0.334 × P_mercado^0.883
```

Se usa en el resultado mostrado solo si las cuotas tienen 2 horas o menos. En validación superó al modelo sin cuotas en
más de 0.002 de log loss, como exigían las reglas. Se entrenó con cuotas de **cierre**, que no son iguales a las cuotas
en vivo.

Las sugerencias y el valor esperado usan el **modelo sin cuotas**.

## Goles y marcadores

Dixon-Coles crea una matriz de marcadores. Las zonas de victoria local, empate y victoria visitante se ajustan para que
sumen exactamente el 1X2 mostrado. De esa matriz salen los marcadores, los goles esperados y los mercados.

Para las sugerencias de goles se usa otra matriz, ajustada al 1X2 **sin cuotas**. Por eso, la probabilidad de una
sugerencia puede ser distinta a la que aparece en la tabla de mercados.

Las últimas fila y columna acumulan los marcadores de 12 goles o más, para no perder probabilidad. La web muestra hasta
5 goles por equipo.

## Validación y prueba

Nunca se mezclan partidos al azar. Antes de cada torneo, los modelos se entrenan solo con partidos anteriores:

| Etapa | Torneos | Partidos | Uso |
|---|---|---:|---|
| Validación | Apertura 2024, Clausura 2025 y Apertura 2025 | 509 | Elegir la configuración, la calibración y las reglas |
| Prueba final | Clausura 2026 y Apertura 2026, hasta el 26/11/2026 | 324 | Evaluar la configuración elegida, una sola vez |

El historial de cada equipo y Dixon-Coles se actualizan con los resultados de fechas anteriores. Los modelos de Tribuo y
la frecuencia histórica se reentrenan antes de cada torneo.

1. **Dixon-Coles:** se probaron 20 configuraciones.
2. **Demás modelos:** la búsqueda tiene 163 configuraciones, incluida la de Dixon-Coles elegida en el paso anterior.
3. **Calibración y ensamble:** para evaluar cada torneo de validación, se ajustan con los otros dos. Los valores finales
   se ajustan con los tres.
4. **Selección:** gana el modelo con menor log loss. Si la diferencia con el mejor es de 0.002 o menos, se elige el más
   simple.
5. **Reglas:** se fijan las sugerencias y el margen de seguridad.
6. **Prueba:** se aplica la configuración sin ajustarla.

`Validator` separa los torneos de prueba antes de calcular las variables. `test` también comprueba que los partidos
procesados sean los mismos que usó `validate`. La semilla es fija, y XGBoost usa un solo hilo para que los resultados se
puedan reproducir.

Las métricas de validación son **optimistas**, porque los mismos partidos se usaron para elegir la configuración. Además,
la calibración de cada torneo puede usar torneos posteriores. Por eso la evaluación principal es la prueba final.

### Rondas de validación

La validación se ejecutó tres veces, **siempre antes de usar la prueba final**:

| Ronda | Cambio | Log loss del modelo elegido |
|---|---|---:|
| 1 | Búsqueda inicial | 0.9648 |
| 2 | Más opciones de Dixon-Coles y regresión logística, y margen obligatorio en las apuestas de valor | 0.9633 |
| 3 | Regla más estricta para las sugerencias. La búsqueda de modelos y sus resultados no cambiaron | 0.9633 |

Entre la segunda y la tercera se ensayó el código de la prueba con los torneos de validación. Los informes están en
[`reports/history`](../reports/history).

### Métricas

| Métrica | Qué mide | Mejor valor |
|---|---|---|
| **Log loss** | Qué tan buenas son las probabilidades. Penaliza mucho equivocarse con demasiada confianza. Es la métrica principal | Menor |
| **RPS** | Error que tiene en cuenta el orden local-empate-visitante | Menor |
| **Brier** | Error cuadrático de las probabilidades | Menor |
| **ECE** | Diferencia entre las probabilidades y lo que ocurre en realidad | Menor |
| **Acierto** | Porcentaje de partidos en los que el resultado más probable ocurrió | Mayor |
| **F1 macro** | Equilibrio entre precisión y exhaustividad, con el mismo peso para cada resultado | Mayor |

Los intervalos del 95% de las diferencias y del ROI se calculan con 4,000 remuestreos (*bootstrap*) por **fechas
completas**, porque los partidos del mismo día podrían estar relacionados.

## Resultados

Todos los datos de esta sección son de la prueba final, con 324 partidos.

| Modelo | Log loss | RPS | Brier | Acierto | ECE |
|---|---:|---:|---:|---:|---:|
| **Mercado sin margen** | **1.0265** | **0.2120** | **0.6162** | **49.1%** | **0.021** |
| Modelo elegido + cuotas | 1.0426 | 0.2170 | 0.6269 | 48.1% | 0.051 |
| **Regresión logística (elegida)** | 1.0677 | 0.2247 | 0.6415 | 46.9% | 0.057 |
| Dixon-Coles | 1.0731 | 0.2258 | 0.6453 | 46.3% | 0.058 |
| Elo | 1.0740 | 0.2259 | 0.6438 | 46.9% | 0.049 |
| Ensamble | 1.0786 | 0.2282 | 0.6495 | 46.6% | 0.065 |
| Random Forest | 1.0797 | 0.2292 | 0.6497 | 46.9% | 0.058 |
| Naive Bayes | 1.0838 | 0.2279 | 0.6493 | 45.4% | 0.051 |
| KNN | 1.0917 | 0.2314 | 0.6566 | 46.6% | 0.069 |
| Frecuencia histórica | 1.0952 | 0.2356 | 0.6654 | 41.4% | 0.055 |
| XGBoost | 1.1017 | 0.2322 | 0.6617 | 47.5% | 0.081 |

Elegir siempre al local acierta el 41.4%.

Diferencia de log loss frente a cada referencia. Un valor negativo favorece al proyecto:

| Comparación | Diferencia | Intervalo del 95% | Conclusión |
|---|---:|---:|---|
| Modelo y frecuencia histórica | −0.0274 | −0.0754 a +0.0242 | No demostrada |
| Modelo y Elo | −0.0063 | −0.0191 a +0.0060 | No demostrada |
| Modelo y ensamble | −0.0109 | −0.0228 a +0.0006 | No demostrada |
| Modelo y mercado | +0.0412 | +0.0149 a +0.0693 | **El mercado fue mejor** |
| Versión con cuotas y mercado | +0.0161 | +0.0019 a +0.0310 | **El mercado fue mejor** |

### Goles

En los cuatro mercados, usar siempre la frecuencia normal dio mejor Brier que el modelo:

| Mercado | Dixon-Coles | Ajustado al 1X2 | Frecuencia normal |
|---|---:|---:|---:|
| Más de 1.5 goles | 0.1783 | 0.1784 | **0.1735** |
| Más de 2.5 goles | 0.2560 | 0.2564 | **0.2500** |
| Más de 3.5 goles | 0.2171 | 0.2173 | **0.2143** |
| Ambos anotan | 0.2509 | 0.2509 | **0.2441** |

El log loss del marcador exacto fue 2.9859 con Dixon-Coles y 2.9938 después del ajuste.

## Sugerencias

### Más predecibles

Una opción debe cumplir todo esto:

1. **Probabilidad:** al menos 65%, o un umbral mayor si así se fijó en validación. El umbral de los tres tipos activos
   es 65%.
2. **Ventaja estimada:** su probabilidad supera la frecuencia normal de esa opción por 5 puntos o más.
3. **Validación de su tipo:** al menos 50 casos, un límite inferior de Wilson del 95% de al menos 60% y un acierto real
   que supere lo normal por 5 puntos o más.
4. **Prueba de su tipo:** con 30 casos o más, se desactiva si acierta menos del 60% o no supera lo normal. Con menos
   casos es experimental y no se sugiere. La prueba solo puede mantener o restringir las reglas.
5. **Datos del partido:** la fase y, si corresponde, la ida o vuelta y el marcador de la ida deben conocerse. Cada equipo
   necesita al menos 10 partidos en los últimos 365 días.

Las sugerencias automáticas también necesitan:

- Un horario confirmado.
- Todos los resultados que B o C hayan publicado en los últimos 30 días para ambos equipos, ya confirmados.
- Datos de Wikipedia consultados en las últimas 36 horas y una última actualización que haya pasado los controles.
- Que no haya una pausa por mal rendimiento. Se activa si, en los últimos **50 partidos** publicados y cerrados, el
  modelo tiene peor log loss que la frecuencia histórica.

El simulador no comprueba estas cuatro últimas condiciones, porque sus predicciones no se publican en el historial.

De cada tipo se toma la opción que más supera lo normal. Entre los tipos activos, la que tiene mayor diferencia es la
**única sugerencia principal** del partido.

| Tipo | Validación | Prueba | Lo normal en la prueba | Estado |
|---|---:|---:|---:|---|
| Doble oportunidad | 317/389 = 81.5% | 182/241 = 75.5% | 65.6% | Activa |
| Resultado 1X2 | 84/112 = 75.0% | 43/71 = 60.6% | 42.7% | Activa |
| Más/menos goles | 190/249 = 76.3% | 97/141 = 68.8% | 68.7% | Activa, con **ventaja no demostrada** |
| Ambos anotan | 15/23 = 65.2% | 2/5 = 40.0% | 54.4% | Desactivada en validación |

Aparece **ventaja no demostrada** cuando el límite inferior de Wilson de la prueba no supera lo normal. Los intervalos de
Wilson no tienen en cuenta una posible relación entre partidos. **Superar lo normal no significa ganar dinero:** depende
de la cuota. No hay cuotas históricas de doble oportunidad ni de goles para calcular su ROI.

### Diferencia con el mercado

```text
valor esperado = probabilidad × (1 − 0.05) × cuota promedio − 1
```

- En 1X2, el valor esperado debe ser de **5% o más** con la cuota promedio. Se muestra como máximo una opción 1X2 por
  partido.
- En goles se aplica la misma regla solo si ese tipo está activo. Siempre se muestra como **valor no demostrado**,
  porque no hay cuotas históricas para comprobarlo.
- Las cuotas deben tener 2 horas o menos, y el partido debe cumplir las condiciones para dar sugerencias.

En la prueba se simularon **144 apuestas 1X2** de 1 unidad:

| Resultado | Valor |
|---|---:|
| Apuestas ganadas | 46 |
| ROI | **−17.4%** |
| Intervalo del 95% | −36.8% a +2.9% |
| Peor racha | 17 fallos seguidos |

La simulación usa la cuota promedio de **cierre**, que no es la que se habría conseguido en vivo. En validación, el ROI
fue de +18.0%, con un intervalo de −3.0% a +40.5%. La diferencia muestra por qué un resultado positivo en validación no
demuestra que haya ganancias.

### Historial

Antes de cada partido confirmado se guardan las probabilidades del modelo y, si existen, las sugerencias. Los cambios se
agregan como registros nuevos, y cuenta la última versión guardada antes del inicio. Las sugerencias vigentes se cierran
con el marcador aceptado a 90 minutos; las retiradas no cuentan en el balance.

Cada registro incluye la huella SHA-256 del anterior. Esto permite detectar ediciones y eliminaciones en medio del
historial, pero **no que se borren los últimos registros ni que se reescriba todo el archivo**, porque no hay una copia
externa con la que compararlo.

El programa no apuesta, no recomienda montos y no crea combinadas.

## Limitaciones

- **El rendimiento cayó mucho** entre la validación (log loss de 0.9633) y la prueba (1.0677). Puede volver a cambiar.
- **En la prueba nunca eligió el empate como resultado más probable**, aunque hubo 85 empates. Sí les asigna una
  probabilidad.
- **La fase puede cambiar mucho el pronóstico.** Para la ida Toluca-Cruz Azul del 2/12/2026, el modelo daba a Toluca
  57% como semifinal de ida y 42% con la fase sin confirmar. Con las cuotas de Pinnacle consultadas el 30/11, el mercado
  le daba cerca de 47% sin el margen. **La causa no se ha investigado.** Podría influir que haya pocos partidos de
  liguilla: en la prueba hubo solo 12 de cuartos, 4 de semifinal y 2 de final. Toma con cautela estos pronósticos.
- **Las sugerencias de goles no demostraron ventaja** sobre la frecuencia normal.
- **La búsqueda de Dixon-Coles quedó en un límite:** `teamSd = 0.50` es el valor más alto que se probó. También podrían
  existir mejores configuraciones fuera de las búsquedas de los demás modelos.
- **Hay pocos datos de algunos equipos**, y las plantillas cambian. Los pesos y la regularización no resuelven del todo
  estos problemas.
- **El descanso solo cuenta partidos de Liga MX.** No incluye Concachampions, Leagues Cup ni selecciones.
- **La prueba cubre dos torneos**, y Apertura 2026 no había terminado. No demuestra cómo funcionará en otros torneos.

## Cómo evaluar cambios

Clausura 2026 y Apertura 2026 ya se usaron como prueba. Para cambiar una variable, un modelo o una regla:

1. Escribe qué esperas mejorar y cómo lo medirás **antes** de ver los resultados.
2. Usa solo datos de validación para elegir la configuración. No uses los resultados de 2026 para ajustarla.
3. Fija la configuración y guarda sus predicciones antes de que se jueguen los **partidos futuros**.
4. Compáralas con la frecuencia histórica y el mercado, en los mismos partidos y con intervalos.
5. Publica también los resultados negativos.

El programa todavía no automatiza una nueva prueba con partidos futuros. `validate --force` cambia la configuración, pero
las reglas y advertencias seguirán usando el resultado de la prueba anterior hasta que se implemente una evaluación
nueva. **No uses ese comando para activar sugerencias de una configuración que no se haya evaluado.**
