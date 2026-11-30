# Guía de uso

[Volver al README](../README.md)

- [Requisitos](#requisitos)
- [Clave de The Odds API](#clave-de-the-odds-api)
- [Primera ejecución](#primera-ejecución)
- [Web](#web)
- [Comandos](#comandos)
- [Predicción desde la consola](#predicción-desde-la-consola)
- [Actualización automática](#actualización-automática)
- [Solución de problemas](#solución-de-problemas)

## Requisitos

- Windows 10 u 11 de 64 bits, con PowerShell.
- [Temurin JDK 21](https://adoptium.net/) instalado en `C:\Program Files\Eclipse Adoptium`, donde lo busca `run.ps1`.
- Conexión a internet. La primera compilación descarga Maven y las bibliotecas.

`run.ps1` usa JDK 21 solo mientras se ejecuta. No cambia `PATH`, `JAVA_HOME` ni la versión predeterminada de Java.
También recompila el programa cuando cambia `pom.xml` o algún archivo de `src/main`.

Si Windows bloquea el script, permite su ejecución solo en la ventana actual:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
```

## Clave de The Odds API

1. Crea una clave del **plan gratis** en <https://the-odds-api.com/>.
2. Copia el archivo de ejemplo:

   ```powershell
   Copy-Item config\local.properties.example config\local.properties
   ```

3. Escribe tu clave después de `THE_ODDS_API_KEY=`.

Si existe la variable de entorno `THE_ODDS_API_KEY`, tiene prioridad sobre el archivo. Git ignora
`config/local.properties`, y la clave no se envía al navegador. **Si se publica o se comparte, cámbiala** en The Odds
API.

Sin clave, el programa funciona con el calendario de Wikipedia y football-data. Ese calendario no es en vivo, no
incluye cuotas actuales y sus horarios no se dan por confirmados, así que **no habrá sugerencias** para esos partidos.

## Primera ejecución

Ejecuta los comandos en este orden. Si uno falla, resuelve el problema antes de continuar.

| Paso | Comando | Resultado |
|---|---|---|
| 1 | `.\run.ps1 download` | Descarga las fuentes en `data/raw` |
| 2 | `.\run.ps1 clean` | Cruza los partidos y comprueba la calidad |
| 3 | `.\run.ps1 validate` | Compara los modelos y guarda la configuración en `models/selection.json` |
| 4 | `.\run.ps1 test` | Ejecuta la prueba final y guarda `models/test_result.json` |
| 5 | `.\run.ps1 train` | Entrena y activa el modelo de producción |
| 6 | `.\run.ps1 update` | Actualiza las fuentes, el calendario y las sugerencias |
| 7 | `.\run.ps1 serve` | Abre la web |

No ejecutes `clean` entre `validate` y `test`. Si los partidos procesados cambian, `test` se detiene y tendrás que
repetir `validate`.

**`test` está diseñado para usarse una sola vez.** Guarda el intento en `models/test_usage.json` antes de empezar, así
que un intento fallido también cuenta. Para detectar errores sin usar la prueba, ejecuta antes:

```powershell
.\run.ps1 test --rehearsal
```

El ensayo usa los torneos de validación y excluye los de la prueba. No borres `test_usage.json` para repetirla: los
resultados dejarían de ser una evaluación independiente. Consulta
[cómo se evalúan los modelos](modelos.md#validación-y-prueba).

## Web

```powershell
.\run.ps1 serve
```

Se abre <http://127.0.0.1:7070>, accesible solo desde tu PC. Para cerrar la aplicación, pulsa `Ctrl+C` en la ventana de
PowerShell.

| Sección | Contenido |
|---|---|
| **Partidos** | Últimos resultados, próximos partidos y sugerencias del día. Haz clic en un próximo partido para ver su análisis |
| **Tabla** | Clasificación de la fase regular del torneo más reciente, calculada con los partidos aceptados |
| **Simulador** | Probabilidades para el partido y la fecha que elijas. Las cuotas son opcionales |
| **Historial** | Sugerencias acertadas, falladas, pendientes y retiradas |
| **Rendimiento** | Resultados de la prueba final. Necesita `reports/test.json`, que `test` crea en tu PC |
| **Datos** | Estado de las fuentes, créditos, calidad de los datos y modelo activo |

El análisis de cada partido incluye:

- **Comparativa:** Elo, forma, goles, resultados en casa o fuera y descanso.
- **Últimos partidos y enfrentamientos:** hasta 5 en cada lista. Si hubo prórroga, se muestra el marcador a 90 minutos.
- **Marcador exacto y mercados:** resultado, doble oportunidad, goles y ambos anotan. La **cuota mínima justa** es
  `1 / probabilidad` y no incluye margen de seguridad.
- **Modelos:** probabilidades de cada modelo y todas las variables del partido.
- **Sugerencia:** su historial en la prueba o el motivo por el que no hay ninguna. "Lo normal" es la frecuencia
  histórica de esa opción.

La web usa el horario del centro de México, y todos los resultados son a **90 minutos más compensación**. "Por conf."
significa que el horario todavía no está confirmado. El navegador recuerda si elegiste el modo claro u oscuro.

La página se actualiza cada minuto. Lo pospone si tienes un detalle abierto o estás usando un elemento de la sección.
Entre dos actualizaciones manuales con **Actualizar** hay que esperar 5 minutos.

La tabla desempata por diferencia de goles y goles a favor. No aplica los demás criterios oficiales, por lo que **puede
diferir de la tabla oficial**.

## Comandos

Ejecuta `.\run.ps1 <comando>` desde la carpeta del proyecto. Para ver las opciones de un comando de Java, agrega
`--help`; por ejemplo, `.\run.ps1 predict --help`. `install-task` y `uninstall-task` los gestiona PowerShell y no tienen
esa opción.

| Comando | Qué hace |
|---|---|
| `serve` | Abre la web e inicia las actualizaciones. Opciones: `--port 8080` y `--no-browser` |
| `today` | Muestra los partidos de hoy, los próximos y las sugerencias |
| `predict` | Calcula las probabilidades de un partido |
| `update` | Actualiza los datos, el historial y las sugerencias, y reentrena si hace falta |
| `download` | Solo descarga las fuentes |
| `clean` | Cruza los datos y genera el informe de calidad |
| `validate` | Compara configuraciones. Si la prueba ya se usó, solo las cambia con `--force` |
| `test` | Ejecuta la prueba final. Con `--rehearsal`, hace un ensayo |
| `train` | Entrena y activa un modelo con la configuración fijada |
| `rollback` | Vuelve a la versión anterior del modelo. Si se repite, regresa a la más reciente |
| `install-task` | Crea o reemplaza la tarea diaria de Windows |
| `uninstall-task` | Elimina la tarea diaria |

`validate --force` cambia la configuración, pero **no permite repetir la prueba final**. La configuración nueva tendrá
que evaluarse con partidos futuros. Los resultados y las reglas que ya estaban guardados corresponden a la anterior, así
que no sirven para evaluar la nueva.

## Predicción desde la consola

Los identificadores de los equipos están en la columna `id` de [`config/teams.csv`](../config/teams.csv). La fecha no
puede haber pasado y debe ser posterior al último partido procesado. Cambia las fechas de estos ejemplos antes de
usarlos.

```powershell
# Fase regular
.\run.ps1 predict --home america --away guadalajara --date 2027-01-16 --matchday 2

# Semifinal de ida
.\run.ps1 predict --home toluca --away cruzazul --date 2026-12-02 --stage SEMIFINAL --leg 1

# Semifinal de vuelta: goles de cada equipo en la ida
.\run.ps1 predict --home cruzazul --away toluca --date 2026-12-05 --stage SEMIFINAL --leg 2 `
  --first-leg-home 1 --first-leg-away 2

# Con cuotas decimales: local, empate y visitante
.\run.ps1 predict --home america --away guadalajara --date 2027-01-16 --odds "2.10,3.40,3.30"
```

En la vuelta, `--first-leg-home` son los goles que marcó en la ida **el equipo que ahora es local**. Las cuotas escritas
a mano se consideran actuales. Agrega `--json` para obtener el resultado completo.

Las fases son `REGULAR`, `PLAYIN`, `QUARTERFINAL`, `SEMIFINAL` y `FINAL`. Si no indicas una, se usa `REGULAR`. Con
`UNKNOWN` se calcula una predicción, pero sin sugerencia. Las predicciones manuales no se guardan en el historial.

## Actualización automática

### Con la web abierta

Cada 10 minutos, el programa revisa si hay algo pendiente:

| Consulta | Frecuencia | Costo |
|---|---|---:|
| Próximos partidos | Cada 30 minutos, aproximadamente | 0 |
| Cuotas | Hasta 4 veces al día, solo si hay partidos por jugar: desde las 09:00 y dentro de los 90 minutos previos a cada bloque | 2 créditos |
| Marcadores | Hasta 2 veces al día, solo si faltan resultados recientes | 2 créditos |
| Demás fuentes y limpieza | Una vez al día desde las 09:00 y al recibir marcadores nuevos | 0 |

Las consultas con costo se detienen antes de pasar de **450 créditos al mes**. Si el consumo del mes no se conoce, el
programa no gasta créditos: primero lo consulta sin costo. Si una consulta con costo falla, no se repite de inmediato,
porque podría haberse cobrado.

### Con la web cerrada

```powershell
.\run.ps1 install-task
```

La tarea `LigaMX-Predictor-Update` se ejecuta todos los días a las 09:00, según el reloj de la PC:

- Usa tu cuenta de Windows, sin permisos de administrador. Necesita que tengas la sesión iniciada.
- Si se perdió la hora programada, Windows la ejecuta cuando sea posible.
- Guarda el resultado de la última ejecución en `logs/scheduled-update.log`.
- Si otra actualización está en curso, no inicia una segunda.

Si mueves la carpeta del proyecto, vuelve a ejecutar `install-task`. Para eliminar la tarea, usa
`.\run.ps1 uninstall-task`.

### Reentrenamiento

`update` reentrena si hay **9 partidos nuevos** o si cambió alguno ya usado. El modelo nuevo se activa solo si se puede
volver a cargar, da las mismas predicciones y sus probabilidades son válidas. Si falla, sigue activo el anterior. La
configuración y los umbrales no cambian automáticamente.

## Solución de problemas

| Problema | Qué hacer |
|---|---|
| `No se encontro Temurin JDK 21` | Instala Temurin JDK 21 en su carpeta predeterminada |
| Windows no permite ejecutar `run.ps1` | Ejecuta `Set-ExecutionPolicy -Scope Process Bypass` en esa ventana |
| El puerto 7070 está ocupado | Cierra la otra ventana de la aplicación o usa `.\run.ps1 serve --port 8080` |
| La compilación falla porque un archivo está en uso | Cierra la web con `Ctrl+C` y vuelve a intentarlo |
| `Todavía no hay un modelo` | Completa los pasos de [Primera ejecución](#primera-ejecución) |
| `Los datos cambiaron después de la validación` | Si aún no usaste la prueba, repite `validate` y después `test` |
| `La prueba final ya se usó` | Es intencional. Las configuraciones nuevas se evalúan con partidos futuros |
| El control de calidad no se aprueba | Revisa `reports/data_quality.json`, `data/processed/rejected_matches.csv` y los problemas mostrados. Se conserva el último `matches.csv` válido |
| Aparece un equipo sin relacionar | [Agrégalo con su fuente exacta](datos.md#equipos-y-nombres); no lo relaciones solo porque el nombre se parezca |
| No hay partidos en vivo ni cuotas | Revisa la clave y los créditos en **Datos**. Las cuotas solo se piden en días con partidos por jugar |
| No hay sugerencias | Abre el partido para ver el motivo. También es normal si ninguna opción cumple las reglas |
| "Los datos no están al día" | Pulsa **Actualizar** y revisa las fuentes en **Datos** |
| No aparece la sección Rendimiento | En un repositorio recién clonado, primero debes ejecutar `test` |
| La web muestra la versión anterior | Reinicia `serve` y recarga con `Ctrl+F5` |
| `El historial de sugerencias fue modificado` | El archivo `data/picks/ledger.jsonl` cambió fuera de la aplicación. Conserva una copia y restaura un respaldo, si tienes uno |
| Un reentrenamiento dio problemas | Ejecuta `.\run.ps1 rollback` |

Los errores de la actualización diaria aparecen en la sección **Datos** y en `logs/scheduled-update.log`. Antes de
compartir archivos o registros, comprueba que no incluyan `config/local.properties`.
