# Datos

[Volver al README](../README.md)

- [Fuentes](#fuentes)
- [Cobertura](#cobertura)
- [Cómo se acepta un partido](#cómo-se-acepta-un-partido)
- [Fechas y horarios](#fechas-y-horarios)
- [Marcadores](#marcadores)
- [Control de calidad](#control-de-calidad)
- [Cuotas y calendario en vivo](#cuotas-y-calendario-en-vivo)
- [Equipos y nombres](#equipos-y-nombres)
- [Archivos](#archivos)
- [Licencias y redistribución](#licencias-y-redistribución)

## Fuentes

El código y los informes identifican las fuentes con una letra:

| | Fuente | Para qué se usa |
|---|---|---|
| **A** | [football-data.co.uk](https://www.football-data.co.uk/mexico.php), `MEX.csv` | Resultados y cuotas de cierre desde 2012 |
| **B** | [Wikipedia en español](https://es.wikipedia.org/), artículos de cada torneo | Comprobación, fases, ida y vuelta, y calendario desde Apertura 2019 |
| **C** | [The Odds API](https://the-odds-api.com/) | Próximos partidos, cuotas actuales y marcadores recientes |
| **D** | football-data.co.uk, `new_league_fixtures.csv` | Calendario de respaldo si C no está disponible. No es en vivo |
| **E** | [openfootball/world](https://github.com/openfootball/world/tree/master/north-america/mexico) | Comprobación, fases y marcadores a 90 minutos, de 2010-11 a 2024-25 |

Las fuentes podrían no ser independientes entre sí. Que coincidan ayuda a detectar errores, pero **no garantiza que el
dato sea correcto**.

## Cobertura

Al 30 de noviembre de 2026 hay **5,480 partidos aceptados**:

| Estado | Partidos | Uso |
|---|---:|---|
| `CONFIRMED` | 4,812 | Coinciden al menos dos fuentes |
| `WARMUP` | 668 | De 2010 a 2012, solo en E. Inicializan el historial de los equipos (como Elo y forma); los modelos de clasificación no los usan como ejemplos de entrenamiento |
| `SINGLE_SOURCE` | 0 | Solo están en A y nada los contradice |

Estas son las fuentes que coinciden en los partidos confirmados:

| Fuentes | Partidos |
|---|---:|
| A + E | 2,352 |
| A + B + E | 1,958 |
| A + B | 495 |
| B + C | 4 |
| B + E | 3 |

De los **4,812 partidos de A**, se aceptaron 4,808 y se omitieron 4:

- **2 decididos administrativamente:** Atlas-América (20/02/2021) y Querétaro-Atlas (05/03/2022).
- **2 con contradicciones sin mayoría:** Puebla-Toluca y Veracruz-Pumas, de noviembre de 2015.

También se omitió un partido que solo está en B: Juárez-Pachuca (23/11/2025). Otros 6 tenían conflictos, pero dos
fuentes coincidían. Están en `conflicts.csv`.

## Cómo se acepta un partido

Los registros se agrupan por torneo, local y visitante. Si esos equipos se enfrentaron más de una vez con la misma
localía, se emparejan las fechas más cercanas, con un máximo de 10 días de diferencia.

| Caso | Resultado |
|---|---|
| Dos o más fuentes coinciden en fecha **y** marcador | `CONFIRMED`. Si otra los contradice, el conflicto queda registrado |
| Solo está en A, sin contradicciones | `SINGLE_SOURCE` |
| Solo está en E y es anterior a julio de 2012 | `WARMUP` |
| Solo está en B, C o E, fuera del caso anterior | Se omite hasta tener otra fuente |
| Hay contradicciones sin mayoría, el cruce es ambiguo o el resultado fue administrativo | Se omite y se guarda el motivo |

- **No se combinan datos contradictorios:** la fecha y el marcador aceptados vienen de las mismas fuentes.
- **C no puede confirmar un resultado sin B.** Además, B no debe indicar prórroga, porque el marcador de C podría
  incluirla. Un resultado que solo está en C es provisional: no se usa en los modelos ni para cerrar sugerencias.
- **Las cuotas de A** solo se conservan si A coincide con la fecha y el marcador aceptados.
- **Los partidos confirmados con B y C** se vuelven a cruzar cuando aparecen en A.

En las series a ida y vuelta, el programa busca el partido inverso en todos los registros, incluso si ese partido fue
rechazado. Así, la vuelta no se marca como ida por error.

El estadio no se usa para aceptar partidos ni como variable.

## Fechas y horarios

- **A y D:** se interpretan en la hora de Reino Unido (`Europe/London`). La conversión se comprobó con partidos de
  verano e invierno.
- **C:** usa UTC.
- **B y E:** se usa la fecha local que publican. En el calendario, las horas de B se interpretan en el horario del
  centro de México.

Para comparar una fecha con A o C, se acepta la fecha de Ciudad de México o la de la zona horaria del equipo local. No se
acepta cualquier diferencia de un día. "Hoy" siempre es la fecha de Ciudad de México.

México dejó de aplicar el horario de verano en casi todo el país en 2022, con excepciones como Tijuana y Ciudad
Juárez. Las zonas horarias de Java contemplan estos cambios.

## Marcadores

El marcador objetivo es a **90 minutos más compensación**, sin prórroga ni penales:

- **E:** en los partidos con prórroga o penales se usa el marcador a 90 minutos que aparece entre paréntesis. Por
  ejemplo, `3-0 a.e.t. (0-0)` se guarda como 0-0.
- **B:** en los partidos con prórroga se cuentan los goles hasta el minuto 90, incluidos los de `90+X`. Si la lista de
  goles no coincide con el marcador final, B no vota en el marcador.
- **A:** normalmente publica el marcador a 90 minutos, pero hay excepciones. En la final Guadalajara-Tigres de 2023
  publica 2-3, con la prórroga incluida. B y E coinciden en 2-2, que es el marcador aceptado.

Los partidos con prórroga tienen la marca `EXTRA_TIME`. Si solo A puede dar el marcador a 90 minutos, también llevan
`A_ONLY_90_MIN`.

## Control de calidad

El control falla si ocurre algo de esto:

- Se acepta menos del **95%** de los partidos de A en total.
- Se acepta menos del **90%** de los partidos de A en algún torneo.
- Aparece un equipo sin relacionar.
- En A, aceptados + rechazados + ilegibles no suman el total.

Si falla, **se conserva el último `matches.csv` válido** y el resultado nuevo se guarda en `matches.failed.csv`.
`update` tampoco reentrena. Las reglas no se relajan automáticamente.

Además de las pruebas automáticas, se compararon **40 partidos** con los textos originales, sin usar los parsers de
Java. Incluían prórrogas, los tres casos B+E y distintas combinaciones de fuentes. Los 40 marcadores coincidieron. En
unos 6 partidos de Wikipedia, la fecha estaba en una celda compartida que esa revisión no leyó; esas fechas se
comprobaron al cruzarlas con A.

## Cuotas y calendario en vivo

### Cuotas

Las cuotas actuales vienen de las casas de la región `eu` de The Odds API:

- Solo se usa `h2h`. Se excluye `h2h_lay`, que sirve para apostar en contra.
- La suma de las probabilidades implícitas de cada casa debe estar entre 0.97 y 1.20. Así se descartan errores como
  1.04 / 1.01 / 1.04.
- Cada partido o línea de goles necesita al menos **3 casas**.
- En goles solo se usan las líneas de 1.5, 2.5 y 3.5. Otras, como 3.0, permiten devolver la apuesta.
- Se toma como referencia la actualización **más antigua** entre las casas usadas. Las cuotas de más de **2 horas** se
  muestran como antiguas y no se usan.

Las cuotas con valor 0 se tratan como faltantes. Una casa mostrada puede no estar disponible para ti.

### Horarios

| Estado | Significado |
|---|---|
| `CONFIRMED` | C y B coinciden, con una diferencia máxima de 45 minutos |
| `CONFLICT` | Las fuentes no coinciden o C muestra una hora provisional. Se muestra el horario de B |
| `UNCONFIRMED` | Solo hay una fuente, B aún no tiene la hora o se usa D como respaldo |

Solo puede haber sugerencias automáticas si el estado es `CONFIRMED`.

The Odds API suele usar `00:00Z` como hora provisional y puede mantener ese registro después de publicar el horario
real. Si hay varios registros con el mismo local y visitante en un periodo de 5 días, el programa conserva uno:

1. Si hay registros con hora real, descarta los provisionales.
2. Si quedan varios, elige el más cercano a Wikipedia. Si el partido no tiene horario en Wikipedia, usa el último.

Un partido que realmente empiece a las 00:00 UTC (18:00 en el centro de México) también se considera provisional al
eliminar duplicados. Si Wikipedia indica esa misma hora, el horario sí se confirma.

## Equipos y nombres

Los nombres deben coincidir exactamente, sin distinguir mayúsculas, acentos ni espacios repetidos. **Nunca se relacionan
solo por parecido.**

[`config/teams.csv`](../config/teams.csv) contiene los equipos:

| Columna | Contenido |
|---|---|
| `id` | Identificador único. No debe cambiar, porque se usa en los datos y el historial |
| `name` | Nombre que se muestra |
| `zone` | Zona horaria del equipo, por ejemplo `America/Tijuana` |
| `abbr` | Abreviatura para la web |
| `color1`, `color2` | Colores aproximados para la playera genérica, en formato `#rrggbb` |

[`config/team_aliases.csv`](../config/team_aliases.csv) relaciona los nombres de las fuentes:

| Columna | Contenido |
|---|---|
| `alias` | Nombre exacto en la fuente. En Wikipedia es el título enlazado, no el texto visible |
| `team` | `id` del equipo |
| `from`, `to` | Fechas opcionales de validez, ambas incluidas (`AAAA-MM-DD`) |

Las fechas de validez son necesarias porque football-data usa el mismo nombre para franquicias distintas:

- **"Atl. San Luis"** era San Luis FC hasta junio de 2013. Desde julio de 2019 es Atlético de San Luis.
- **"Chiapas"** era Jaguares hasta junio de 2013. Después es Chiapas FC.

Monarcas, Mazatlán y Atlante se tratan como equipos distintos y no heredan el historial de los demás. Un equipo que
regresa conserva su Elo, pero este se acerca al valor inicial según el tiempo que estuvo fuera.

**Para agregar un equipo:**

1. Comprueba en la fuente qué equipo es y desde qué fecha se usa el nombre.
2. Si es nuevo, agrégalo a `teams.csv`.
3. Agrega sus nombres a `team_aliases.csv`. Usa fechas si el mismo nombre corresponde a más de un equipo.
4. Ejecuta `.\run.ps1 clean` y revisa los equipos sin relacionar, los rechazos y la cobertura.

`config/corrections.csv` está reservado para correcciones manuales. **La versión actual todavía no lo aplica**, así que
agregar filas no cambia los datos.

## Archivos

| Ruta | Contenido | En Git |
|---|---|:---:|
| `config/teams.csv`, `config/team_aliases.csv` | Equipos y nombres | Sí |
| `config/local.properties` | Clave de The Odds API | **No** |
| `data/raw/` | Archivos originales de A, B, D y E | No |
| `data/raw/manifest.json` | URL, fecha, SHA-256 y, si existe, la versión o la fecha de modificación indicada por la fuente | No |
| `data/raw/archive/` | Versiones anteriores de los archivos que cambiaron | No |
| `data/processed/matches.csv` | Partidos aceptados | No |
| `data/processed/rejected_matches.csv` | Partidos omitidos y su motivo | No |
| `data/processed/conflicts.csv` | Conflictos en los que coincidían al menos dos fuentes | No |
| `data/live/` | Respuestas procesadas de C, créditos y estado de las actualizaciones | No |
| `data/picks/ledger.jsonl` | Historial de predicciones y sugerencias | No |
| `models/` | Configuración, uso y resultado de la prueba, y versiones del modelo | No |
| `reports/data_quality.json` | Último informe de calidad | Sí |
| `reports/validation.json` | Última validación | Sí |
| `reports/test.json` | Prueba final con resultados por partido | No |
| `reports/history/` | Copias de las validaciones, la configuración, el registro de uso y el resumen de la prueba. La copia con resultados por partido (`test-final.json`) no se publica | Sí, salvo esa copia |

Columnas de `matches.csv`:

| Columnas | Contenido |
|---|---|
| `tournament` | `AAAA-A` para Apertura y `AAAA-C` para Clausura |
| `date`, `kickoff_utc` | Fecha del partido e inicio en UTC, si se conoce |
| `home`, `away` | Identificadores de los equipos |
| `home_goals`, `away_goals` | Goles a 90 minutos |
| `stage`, `matchday`, `leg` | Fase, jornada y partido de la serie (`1` ida, `2` vuelta, `0` no aplica o se desconoce) |
| `confidence`, `sources`, `flags` | Estado, fuentes que coinciden y marcas |
| `attendance`, `yellows`, `reds` | Datos de Wikipedia, si existen. Las tarjetas son el total del partido |
| `odds_home`, `odds_draw`, `odds_away` | Cuotas promedio de cierre de A, si existen |

## Licencias y redistribución

- **football-data.co.uk:** no se encontraron condiciones de reutilización en las páginas revisadas. Sus archivos, los
  datos procesados y los resultados por partido de la prueba no se incluyen en el repositorio. No los redistribuyas sin
  comprobar antes que tienes permiso.
- **openfootball:** publicado con CC0.
- **Wikipedia:** su texto se publica con CC BY-SA. El contenido pertenece a los autores de cada artículo. El manifiesto
  local guarda el enlace a la revisión exacta que se usó. Si redistribuyes contenido, cumple las condiciones de
  atribución y licencia.
- **The Odds API:** según las condiciones revisadas el 30/11/2026, permite guardar y mostrar sus datos, pero no
  revenderlos ni redistribuirlos como un producto de datos. Consulta sus
  [condiciones vigentes](https://the-odds-api.com/terms-and-conditions.html).

Esta es una descripción de las fuentes, no asesoría legal.
