# Arquitectura

[Volver al README](../README.md)

- [Vista general](#vista-general)
- [Estructura](#estructura)
- [Flujo de actualización](#flujo-de-actualización)
- [Entrenamiento y versiones](#entrenamiento-y-versiones)
- [Interfaz web](#interfaz-web)
- [API local](#api-local)
- [Seguridad y privacidad](#seguridad-y-privacidad)
- [Manejo de errores](#manejo-de-errores)
- [Pruebas](#pruebas)
- [Cómo hacer cambios](#cómo-hacer-cambios)

## Vista general

```mermaid
flowchart LR
    subgraph Fuentes
        A[football-data]
        B[Wikipedia]
        E[openfootball]
        C[The Odds API]
    end
    A & B & E --> RAW[data/raw]
    RAW --> REC[Cruce y control de calidad]
    C --> LIVE[data/live]
    LIVE -->|marcadores| REC
    REC --> M[matches.csv]
    M --> F[FeatureBuilder]
    F --> T[Entrenamiento y evaluación]
    T --> MOD[models]
    RAW -->|calendario| CAL[Schedule]
    LIVE -->|calendario| CAL
    LIVE -->|cuotas| P
    M --> P[PredictionService]
    MOD --> P
    CAL --> S[AppService]
    P --> S
    S <--> H[(Historial)]
    S --> W[Web]
    S --> CLI[Consola]
```

El programa guarda todo en archivos CSV y JSON, además de los modelos de Tribuo. **No usa una base de datos.**

## Estructura

```text
liga-mx-predictor/
├── config/                  Equipos, nombres y clave local
├── docs/                    Documentación y capturas
├── reports/                 Calidad de los datos, validación y prueba
├── src/main/java/mx/ligamx/predictor/
│   ├── app/                 Servicios, predicciones, versiones del modelo y tabla
│   ├── automation/          Actualizaciones, créditos, bloqueo y reentrenamiento
│   ├── clean/               Equipos, horarios, cruce y control de calidad
│   ├── cli/                 Comandos de consola
│   ├── domain/              Partidos, fases, fuentes y cuotas
│   ├── evaluation/          Validación, prueba, métricas e intervalos
│   ├── features/            Elo, variables y preprocesamiento
│   ├── ingest/              Descarga y lectura de las fuentes
│   ├── live/                The Odds API y calendario
│   ├── model/               Modelos, marcadores, calibración y ensamble
│   ├── picks/               Mercados, reglas e historial
│   ├── util/                Archivos, JSON, rutas y HTTP
│   └── web/                 Servidor y API local
├── src/main/resources/public/   Interfaz web
├── src/test/                Pruebas automáticas
├── pom.xml                  Versiones de las dependencias
├── mvnw.cmd                 Maven Wrapper
└── run.ps1                  Compilación, ejecución y tarea de Windows
```

`data/`, `models/`, `logs/` y `target/` se crean en cada PC y no se suben a Git. La [guía de datos](datos.md#archivos)
describe los archivos principales.

Estas son las clases principales:

| Clase | Responsabilidad |
|---|---|
| `Downloader` | Descarga las fuentes A, B, D y E por separado. Si una falla, continúa con las demás |
| `RawStore` | Guarda los archivos originales, su huella y las versiones anteriores |
| `TeamResolver` | Identifica a los equipos por nombre exacto y fecha |
| `MatchReconciler` | Cruza las fuentes y aplica las reglas de aceptación |
| `QualityGate` | Comprueba la cobertura, los totales y los equipos sin relacionar |
| `FeatureBuilder` | Calcula las variables para entrenar y predecir |
| `DixonColesModel`, `ScoreMatrix` | Calculan los goles y la probabilidad de cada marcador |
| `ModelFactory`, `TribuoModel` | Entrenan, guardan y cargan los modelos |
| `Validator`, `FinalTest` | Eligen la configuración y la evalúan por separado |
| `ModelStore` | Guarda las versiones y controla cuál está activa |
| `PredictionService` | Combina los modelos, las cuotas, los mercados y las sugerencias |
| `OddsApiClient`, `CreditBudget`, `SpendPolicy` | Consultan The Odds API y limitan los créditos |
| `Schedule` | Cruza el calendario, confirma los horarios y elimina duplicados |
| `PickRules`, `PickLedger` | Aplican las reglas y guardan el historial |
| `LeagueView` | Calcula los resultados recientes, los enfrentamientos y la tabla |
| `AppService` | Coordina las funciones que usan la web, `today`, `predict`, `update` y `train` |
| `UpdateScheduler` | Ejecuta las actualizaciones mientras la web está abierta |
| `WebServer` | Publica la web y la API local |

## Flujo de actualización

Este es el proceso de `update`. Lo usan la consola, la tarea diaria, el botón **Actualizar** y la web cuando corresponde
una actualización completa.

```mermaid
flowchart TD
    I[Inicio] --> L{¿Hay otra actualización en curso?}
    L -->|Sí| X[Salir sin cambios]
    L -->|No| C[Consultar The Odds API según las reglas y los créditos]
    C --> D[Descargar las demás fuentes]
    D --> R[Cruzar los datos]
    R --> Q{¿Aprueba el control de calidad?}
    Q -->|No| K[Conservar datos y modelo]
    Q -->|Sí| S[Cerrar las sugerencias con resultados confirmados]
    S --> N{¿Hay que reentrenar?}
    N -->|Sí| T[Entrenar, comprobar y activar]
    N -->|No| P[Guardar el estado]
    T --> P
    K --> P
    P --> G[Recalcular y publicar sugerencias]
```

- Las sugerencias se cierran **antes** de reentrenar. Cada registro conserva la versión del modelo que hizo la
  predicción.
- Si el control de calidad falla, las sugerencias se pausan. Las que ya se habían publicado se retiran si el partido no
  ha empezado.
- Un archivo de bloqueo evita que la web y la tarea de Windows ejecuten este proceso a la vez. Windows lo libera si el
  programa se cierra. **Los comandos `download`, `clean`, `validate`, `test`, `train` y `rollback` no usan este
  bloqueo**; no los ejecutes durante una actualización.

Con la web abierta, cada 10 minutos también hay una revisión breve del calendario, las cuotas, los marcadores y las
sugerencias. Solo ejecuta el proceso completo si llegaron marcadores nuevos o si falta la actualización diaria desde las
09:00.

## Entrenamiento y versiones

Cada versión del modelo tiene su propia carpeta:

```text
models/
├── selection.json           Configuración fijada por validate
├── test_usage.json          Registro del uso de la prueba
├── test_result.json         Resultado y reglas después de la prueba
├── current.json             Versión activa y versión anterior
└── AAAAMMDD-HHMMSS/
    ├── metadata.json        Datos usados, variables, configuración y reglas
    ├── <MODELO>.json        Preprocesamiento y configuración
    └── <MODELO>.tribuo      Modelo entrenado
```

La frecuencia histórica se guarda en `metadata.json`. Dixon-Coles se vuelve a ajustar al predecir, con los partidos
anteriores a esa fecha.

Antes de activar un modelo:

1. Se entrenan los modelos con la configuración fijada.
2. Se guardan y se vuelven a cargar desde el disco.
3. Se comparan hasta 50 predicciones. Deben coincidir, ser positivas y sumar 1.
4. `current.json` se reemplaza en una sola operación si el sistema de archivos lo permite.

`metadata.json` incluye una huella de los partidos disponibles hasta el último usado. Si cambia su fecha, sus equipos, su
marcador, su fase o la ida o vuelta, o si se agrega o elimina un partido de ese periodo, `update` reentrena. Si las
variables calculadas no coinciden con las del modelo, no se hace la predicción.

## Interfaz web

La interfaz está en `src/main/resources/public` y usa HTML, CSS y JavaScript, sin frameworks, compilación ni recursos
externos.

| Archivo | Contenido |
|---|---|
| `index.html` | Navegación, secciones y formulario del simulador |
| `app.js` | Consultas, contenido, gráficas y navegación |
| `styles.css` | Diseño claro y oscuro, y adaptación a pantallas pequeñas |
| `theme.js` | Aplica el tema guardado antes de mostrar la página |

| Dirección | Sección |
|---|---|
| `#today` | Partidos |
| `#match/<local>_<visitante>_<AAAA-MM-DD>` | Análisis de un próximo partido |
| `#table` | Tabla |
| `#manual` | Simulador |
| `#history` | Historial |
| `#performance` | Rendimiento |
| `#data` | Datos |

- **Tipografía:** usa Bahnschrift, incluida en Windows 10 y 11, con fuentes alternativas. La página no descarga fuentes.
- **Equipos:** las playeras son dibujos SVG genéricos con los colores de `teams.csv`. No se usan escudos ni logos.
- **Colores de las gráficas:** local en azul, empate en gris y visitante en naranja. El azul y el naranja se comprobaron
  con un validador de daltonismo en ambos temas. Las etiquetas y los porcentajes también identifican cada resultado.
- **Accesibilidad:** los valores de la barra 1X2, los marcadores y la calibración se pueden consultar con el teclado. La
  calibración también se puede ver en una tabla.

## API local

La API es para la propia web. Puede cambiar entre versiones y solo está disponible en tu PC.

| Método y ruta | Respuesta |
|---|---|
| `GET /api/today` | Partidos de hoy, próximos y recientes; predicciones y sugerencias |
| `GET /api/teams` | Equipos, abreviaturas y colores |
| `GET /api/standings` | Tabla de la fase regular más reciente |
| `POST /api/predict` | Predicción manual |
| `GET /api/history` | Balance e historial de sugerencias |
| `GET /api/performance` | Resultado de la prueba final |
| `GET /api/data` | Calidad, fuentes, créditos, modelo, rechazos y conflictos |
| `GET /api/status` | Indica si hay una actualización en curso |
| `POST /api/update` | Inicia una actualización en segundo plano |

Las solicitudes `POST` deben usar `Content-Type: application/json`. Ejemplo para `/api/predict`:

```json
{
  "home": "cruzazul",
  "away": "toluca",
  "date": "2026-12-05",
  "stage": "SEMIFINAL",
  "leg": 2,
  "firstLegHome": 1,
  "firstLegAway": 2
}
```

Otros campos opcionales son `matchday`, `oddsHome`, `oddsDraw` y `oddsAway`. Si incluyes cuotas, envía las tres.

| Código | Significado |
|---|---|
| `200` | Solicitud correcta |
| `202` | Actualización iniciada |
| `400` | Datos no válidos |
| `403` | Servidor, origen o tipo de contenido no permitido |
| `409` | Ya hay una actualización en esta aplicación o hay que esperar |
| `503` | Falta un archivo necesario o no se pudo leer |

`409` solo detecta las actualizaciones iniciadas desde la misma aplicación. Si la tarea de Windows ya está actualizando,
la respuesta es `202`, pero el proceso termina sin cambios.

## Seguridad y privacidad

- **Solo acceso local:** el servidor escucha en `127.0.0.1`. No tiene usuarios ni contraseñas, así que **no lo expongas
  a internet ni a tu red**.
- **Solicitudes externas:** se rechazan otros nombres de servidor y los `POST` enviados desde otros sitios. Esto protege
  contra *DNS rebinding* y solicitudes entre sitios.
- **Contenido:** la política de seguridad (CSP) bloquea scripts externos. Los textos se insertan con `textContent` o como
  nodos de texto, nunca como HTML.
- **Tamaño:** el cuerpo de las solicitudes está limitado a 20 KB.
- **Clave:** solo la usa el servidor. Los mensajes de error de HTTP omiten los parámetros de la URL, porque incluyen la
  clave.
- **The Odds API:** el cliente solo permite `/events`, `/odds` y `/scores`. No puede consultar los endpoints históricos
  de pago.
- **Solicitudes a las fuentes:** usan un `User-Agent` genérico, sin datos personales.

## Manejo de errores

- **Reintentos:** las consultas sin costo se reintentan si falla la red o el servidor responde con 429 o 5xx. La espera
  aumenta en cada intento y respeta `Retry-After`, hasta un máximo de 10 minutos. Si el encabezado usa el formato de
  fecha, no se interpreta esa fecha: se espera al menos un minuto.
- **Consultas con costo:** su costo se reserva antes de hacerlas y no se reintentan de inmediato. El total se corrige
  cuando llega una respuesta correcta con los créditos usados.
- **Wikipedia:** se descargan hasta 4 artículos a la vez, con pausas entre solicitudes, y solo si cambió la revisión.
  También se respeta `maxlag`.
- **openfootball:** todos los archivos se leen del mismo commit.
- **Contenido inesperado:** las descargas se comprueban antes de reemplazar los archivos anteriores.
- **Archivos en uso:** los archivos se escriben primero en uno temporal. Si Windows bloquea el reemplazo, se reintenta
  durante unos 3 segundos. El historial es una excepción, porque solo agrega líneas.
- **Falla una fuente:** se conservan sus últimos archivos y las demás fuentes continúan. Si los últimos próximos
  partidos de The Odds API tienen más de 3 horas, se usa D como respaldo.

## Pruebas

Las **70 pruebas** no necesitan internet ni una clave, una vez descargadas las dependencias:

```powershell
$env:JAVA_HOME = (Get-ChildItem 'C:\Program Files\Eclipse Adoptium' -Directory -Filter 'jdk-21*' |
  Sort-Object Name -Descending | Select-Object -First 1).FullName
.\mvnw.cmd verify
```

| Clase de prueba | Pruebas | Qué comprueba |
|---|---:|---|
| `ParsersTest` | 10 | Formatos de las fuentes, horarios, franquicias, celdas compartidas y prórrogas |
| `MatchReconcilerTest` | 12 | Reglas de aceptación, conflictos, ida y vuelta, y control de calidad |
| `FeatureBuilderTest` | 6 | Fuga de datos, variables, ventaja global, Elo, Dixon-Coles y marcadores |
| `MetricsAndPicksTest` | 10 | Métricas, calibración, modelos, guardado, valor y reglas de sugerencias |
| `LiveTest` | 14 | Clave, errores, créditos, cuotas, marcadores, horarios y duplicados |
| `AutomationTest` | 10 | Historial, consumo, bloqueo, reentrenamiento y datos del simulador |
| `LeagueViewTest` | 2 | Tabla, resultados recientes y prórroga |
| `TribuoSmokeTest` | 6 | Entrenamiento y predicción de los algoritmos de Tribuo, incluida la biblioteca nativa de XGBoost. También prueba AdaBoost, que la aplicación no usa |

La prueba de fuga de datos cambia los resultados del mismo día y posteriores, y comprueba que las variables **no
cambien**. Después modifica un resultado anterior para comprobar que la prueba sí detecta cambios.

El repositorio no incluye pruebas automáticas de la interfaz. La web se revisó por separado en Edge, con clics y
capturas en computadora y en tamaño de celular. **Falta probar** el botón **Actualizar** desde el navegador y la portada
en un día con partidos, cuotas y sugerencias.

## Cómo hacer cambios

1. No subas datos, modelos ni claves. Revisa `git status` y `git diff --cached` antes de cada commit.
2. Agrega una prueba para cada error corregido. Si es posible, usa un ejemplo mínimo del caso real.
3. Si cambias las variables, reentrena y sigue las reglas para
   [evaluar cambios](modelos.md#cómo-evaluar-cambios).
4. Si cambia una fuente, conserva las reglas de cruce y el control de calidad.
5. Cierra la web y ejecuta `.\mvnw.cmd verify`.
6. Actualiza la documentación si cambian los comandos, los datos, la API local o los resultados.
