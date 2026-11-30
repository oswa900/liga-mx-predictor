# Predictor Liga MX

Programa en Java que reúne y limpia resultados de Liga MX, compara varios modelos, predice partidos y se actualiza
solo. Incluye una página web local y comandos de consola. Solo usa datos gratuitos.

> **Solo para mayores de 18 años.** Son estimaciones, sin garantía de acierto ni de ganancias. En la prueba final,
> **las cuotas del mercado predijeron mejor que el modelo** y la simulación de apuestas de valor tuvo un ROI de
> **−17.4%**. Apostar puede hacerte perder dinero.

## Uso

Requiere Windows y Temurin JDK 21. Maven se descarga solo la primera vez. El script no cambia la versión de Java
predeterminada. Ejecuta los comandos en PowerShell, desde esta carpeta:

```powershell
.\run.ps1 serve
```

Se abre `http://127.0.0.1:7070`. Para cerrar el programa, pulsa `Ctrl+C`. Si Windows bloquea el script:

```powershell
powershell -ExecutionPolicy Bypass -File .\run.ps1 serve
```

| Comando | Qué hace |
|---|---|
| `serve` | Abre la web y la actualiza mientras está abierta (`--port`, `--no-browser`) |
| `today` | Muestra los partidos de hoy, los próximos y las sugerencias |
| `update` | Actualiza datos, historial y sugerencias, y reentrena si hace falta |
| `predict` | Predice un partido (ejemplo abajo; `--help` muestra las opciones) |
| `install-task` / `uninstall-task` | Crea o elimina la actualización diaria de Windows (09:00) |
| `rollback` | Vuelve al modelo anterior |
| `download`, `clean` | Descarga los datos; los limpia y cruza |
| `validate`, `test`, `train` | Elige la configuración; ejecuta la prueba final (una sola vez); entrena el modelo |

```powershell
.\run.ps1 predict --home toluca --away cruzazul --date 2026-12-02 --stage SEMIFINAL --leg 1
```

Los identificadores de los equipos están en `config/teams.csv`. En una instalación nueva, ejecuta en este orden:
`download`, `clean`, `validate`, `test`, `train` y `serve`. `validate` tardó entre 7 y 14 minutos en la PC de
desarrollo. El resultado puede cambiar si los datos se actualizaron.

Para ejecutar las pruebas automáticas:

```powershell
$env:JAVA_HOME = (Get-ChildItem 'C:\Program Files\Eclipse Adoptium' -Filter 'jdk-21*')[0].FullName
.\mvnw.cmd verify
```

### Clave de The Odds API

1. Crea una clave del plan gratis en <https://the-odds-api.com/>. No uses un plan de pago.
2. Copia `config/local.properties.example` como `config/local.properties` y escribe tu clave.

`.gitignore` excluye ese archivo. Si existe la variable `THE_ODDS_API_KEY`, tiene prioridad. La clave solo la usa el
servidor y no se envía al navegador. **Si se expone, cámbiala.** Sin clave se usan próximos partidos de respaldo, que
no son en vivo, y no hay cuotas.

## Datos

| Fuente | Uso |
|---|---|
| [football-data.co.uk](https://www.football-data.co.uk/mexico.php) | Resultados y cuotas de cierre desde 2012; próximos partidos de respaldo |
| [openfootball/world](https://github.com/openfootball/world) (CC0) | Comprobación de resultados y fases, 2010-11 a 2024-25 |
| [Wikipedia en español](https://es.wikipedia.org/) (CC BY-SA) | Comprobación, fases y calendario desde 2019 |
| [The Odds API](https://the-odds-api.com/) | Próximos partidos, cuotas actuales y marcadores recientes |

Los datos de Wikipedia provienen de los artículos de cada torneo y de sus autores. `data/raw/manifest.json` guarda el
enlace a la revisión usada. Los datos descargados no se incluyen en Git. No se encontraron condiciones de reutilización
en las páginas revisadas de football-data.co.uk, así que sus datos no deben redistribuirse.

Al 30/11/2026 hay **5,480 partidos aceptados**:
- **4,812 confirmados** por dos o más fuentes. De ellos, 4 recientes se confirmaron con Wikipedia y The Odds API.
- **668 de 2010-12**, con una sola fuente. Solo sirven para inicializar el Elo y la forma.

De las 4,812 filas de football-data se aceptaron 4,808. Las otras 4 se omitieron: 2 resultados administrativos y 2
contradicciones sin mayoría.

**Reglas:**
- La fecha y el marcador deben coincidir en las mismas fuentes. Si hay una contradicción sin mayoría, el partido se
  omite. Las fuentes podrían no ser independientes, así que la coincidencia no garantiza que el dato sea correcto.
- El marcador es a **90 minutos más compensación**, sin prórroga ni penales. Por ejemplo, football-data muestra la
  final Guadalajara-Tigres de 2023 como 2-3; las otras dos fuentes confirman 2-2 a los 90 minutos.
- football-data usa la hora de Reino Unido. "Hoy" es siempre la fecha de Ciudad de México.
- Los nombres tienen fechas de validez, porque algunas fuentes usan el mismo nombre para franquicias distintas.
- El estadio no se usa.
- Si los datos no pasan el control de calidad, se conservan los anteriores y no se entrena.

## Modelos

| Modelo | Idea |
|---|---|
| Frecuencia histórica | Da siempre los porcentajes habituales de local, empate y visitante. Es la referencia mínima |
| Elo | La fuerza del equipo sube o baja según el rival y el resultado. Una regresión la convierte en probabilidades |
| Dixon-Coles MAP | Estima ataque, defensa y localía para calcular los marcadores. Da más peso a lo reciente y acerca al promedio a los equipos con pocos datos |
| Naive Bayes | Aplica el teorema de Bayes y supone que las variables son independientes. Como aquí muchas están relacionadas, tiende a confiarse demasiado |
| **Regresión logística (elegida)** | Combina las variables con pesos y convierte el resultado en tres probabilidades |
| KNN | Busca partidos parecidos del pasado |
| Random Forest | Promedia muchos árboles de decisión |
| XGBoost | Añade árboles pequeños que corrigen los errores de los anteriores |
| Ensamble | Promedia las probabilidades de todos los modelos |

Elo y Dixon-Coles son propios, aunque Dixon-Coles usa optimizadores de Apache Commons Math y Elo usa la regresión de
Tribuo. Frecuencia y ensamble también son propios. Los demás usan [Tribuo](https://github.com/oracle/tribuo); XGBoost
usa además su biblioteca nativa. En Tribuo, KNN y Random Forest ignoran los pesos por antigüedad, así que en ellos se
compararon distintos periodos.

**Para evitar fuga de datos**, las variables solo usan partidos de días anteriores. La validación usó Apertura 2024,
Clausura 2025 y Apertura 2025. La prueba usó Clausura 2026 y Apertura 2026. Antes de cada torneo se reentrenan los
modelos solo con partidos anteriores.

La validación se ejecutó tres veces **antes** de usar la prueba. En la segunda se amplió la búsqueda de Dixon-Coles y de
la regresión logística, y se exigió un margen de seguridad en las apuestas de valor. En la tercera se añadió una regla
más estricta para las sugerencias; los modelos dieron los mismos resultados. `reports/history` conserva los informes. El repositorio
incluye un resumen de la prueba (`test-final-resumen.json`), sin los resultados partido por partido.

## Resultados de la prueba final

324 partidos que no se usaron para elegir la configuración. Se ejecutó **una sola vez** y no se ajustó nada después,
salvo añadir advertencias. En log loss, menos es mejor.

| | Log loss | Acierto |
|---|---|---|
| Frecuencia histórica | 1.0952 | 41.4% |
| **Regresión logística (elegida)** | **1.0677** | **46.9%** |
| Modelo + cuotas | 1.0426 | 48.1% |
| **Mercado (solo cuotas)** | **1.0265** | **49.1%** |

Diferencia de log loss del modelo (negativa = mejor), con su intervalo del 95%:
- **Frente a la frecuencia histórica:** −0.0274 [−0.0754, +0.0242]. **La ventaja no quedó demostrada.**
- **Frente al mercado:** +0.0412 [+0.0149, +0.0693]. **El mercado fue mejor.** También superó a la versión con cuotas:
  +0.0161 [+0.0019, +0.0310].

| Sugerencias | Aciertos en la prueba | Lo normal | Estado |
|---|---|---|---|
| Doble oportunidad | 182/241 = 75.5% | 65.6% | Activa |
| Resultado 1X2 | 43/71 = 60.6% | 42.7% | Activa |
| Más/menos goles | 97/141 = 68.8% | 68.7% | Activa, con **ventaja no demostrada** |
| Ambos anotan | 2/5 = 40.0% | 54.4% | Desactivada desde la validación |

Superar lo normal **no significa ganar dinero**: depende de la cuota. No hay cuotas históricas de doble oportunidad ni
de goles para calcular su ROI. El ROI de las apuestas de valor 1X2 fue de **−17.4%** [−36.8%, +2.9%] en 144 apuestas.
La peor racha fue de 17 fallos seguidos. La simulación usa la cuota promedio de cierre, que no es la que se habría
conseguido en vivo.

## Sugerencias

- **Más predecibles:** deben tener al menos 65% de probabilidad y superar lo normal por 5 puntos o más. Además, ese tipo
  de sugerencia debe haber superado los controles de validación y no haber sido desactivado por la prueba.
- **Diferencia con el mercado:** compara el modelo sin cuotas con cuotas de 2 horas o menos, de al menos 3 casas. Se
  descartan las cuotas imposibles y las apuestas en contra (*lay*).
- No hay sugerencias si falta confirmar el horario, la fase, la ida o un resultado reciente, ni si hay pocos datos.
  También se pausan si los datos no están al día. Además, se pausan si, en 50 partidos nuevos, el modelo predice peor
  que la frecuencia histórica.
- El historial guarda cada sugerencia antes del partido y muestra también las falladas. Cada registro incluye la huella
  del anterior, lo que permite detectar cambios. **No impide** que alguien reescriba el archivo completo.
- El programa no apuesta, no recomienda montos y no crea combinadas.

## Automatización

- **Con la web abierta:** cada 10 minutos revisa si hay algo pendiente. Consulta los partidos cada 30 minutos, sin
  costo. En los días con partidos pide cuotas hasta 4 veces y, cuando faltan resultados, marcadores hasta 2 veces al
  día. Cada consulta de cuotas o marcadores cuesta 2 créditos. El programa deja de gastar al llegar a 450 de los 500
  créditos mensuales.
- **Con la web cerrada:** la tarea `LigaMX-Predictor-Update` se ejecuta a las 09:00, o después si la PC estaba apagada.
  Necesita que tu sesión de Windows esté iniciada. El registro está en `logs/scheduled-update.log`. Si mueves la
  carpeta, vuelve a ejecutar `install-task`.
- **Reentrenamiento:** ocurre con 9 partidos nuevos o si cambia uno ya usado. El modelo nuevo solo se activa si pasa los
  controles. La configuración no cambia automáticamente.

## Limitaciones

- En la prueba, el modelo elegido **nunca señaló el empate como el resultado más probable**, aunque hubo 85 empates. Sí
  les asigna una probabilidad.
- El rendimiento cayó mucho entre la validación (log loss 0.9633) y la prueba (1.0677). Puede volver a cambiar.
- En Dixon-Coles, uno de los valores elegidos (`teamSd` = 0.50) está en el límite de la búsqueda.
- No usa estadio, lesiones, alineaciones, xG, árbitro, clima, cambios de técnico ni restricciones de público. El
  descanso solo cuenta partidos de Liga MX.
- The Odds API a veces publica una hora provisional (00:00 UTC). Si no coincide con Wikipedia, el horario aparece sin
  confirmar y no hay sugerencias. Esto puede dejar partidos sin sugerencias hasta poco antes del inicio, o incluso
  durante todo el día.
- Si una fuente cambia de formato, deja de ser gratuita o aparece un equipo nuevo, habrá que revisar el programa. Los
  nombres de equipos se añaden en `config/teams.csv` y `config/team_aliases.csv`.
- Clausura 2026 y Apertura 2026 ya se usaron como prueba. Una configuración nueva debe evaluarse con partidos futuros.
