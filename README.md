# Predictor Liga MX

[![Pruebas](https://github.com/oswa900/liga-mx-predictor/actions/workflows/ci.yml/badge.svg)](https://github.com/oswa900/liga-mx-predictor/actions/workflows/ci.yml)

Aplicación en Java que reúne y cruza resultados de Liga MX, compara varios modelos de machine learning y calcula
probabilidades para los próximos partidos. Incluye una web local, comandos de consola y actualización automática.
Solo usa fuentes de datos gratuitas.

![Portada: marcadores, partido principal y calendario](docs/img/portada.png)

> **Solo para mayores de 18 años.** Las probabilidades son estimaciones, sin garantía de acierto ni de ganancias.
> En la prueba final, **las cuotas del mercado predijeron mejor que el modelo**, y las apuestas simuladas de valor
> tuvieron un ROI de **−17.4%**. Apostar puede hacerte perder dinero.

## Qué incluye

- **Datos comprobados:** 5,480 partidos, de los cuales 4,812 están confirmados por al menos dos fuentes.
- **Ocho modelos y un ensamble**, entre ellos Naive Bayes, Elo, Dixon-Coles, Random Forest y XGBoost.
- **Evaluación cronológica:** la prueba final usa torneos que no se usaron para elegir la configuración.
- **Web local:** calendario, análisis de los próximos partidos, tabla general, simulador, historial y rendimiento.
- **Sugerencias con reglas fijas:** se guardan antes de cada partido, y las falladas también se muestran.
- **Actualización automática**, con límite de créditos para The Odds API.

## Inicio rápido

Necesitas **Windows 10 u 11**, **Git**, conexión a internet y [Temurin JDK 21](https://adoptium.net/) en su carpeta
predeterminada. Maven se descarga solo.

```powershell
git clone https://github.com/oswa900/liga-mx-predictor.git
cd liga-mx-predictor
Copy-Item config\local.properties.example config\local.properties
```

Para ver cuotas y partidos en vivo, crea una clave del plan gratis de [The Odds API](https://the-odds-api.com/) y
escríbela en `config/local.properties`. Git ignora ese archivo. Sin clave, la aplicación usa un calendario de respaldo
que no es en vivo.

El repositorio no incluye los datos ni los modelos. La primera vez, ejecuta estos comandos en orden y continúa solo si
el anterior termina sin errores:

```powershell
Set-ExecutionPolicy -Scope Process Bypass   # Solo afecta a esta ventana
.\run.ps1 download
.\run.ps1 clean
.\run.ps1 validate    # Tardó entre 7 y 14 minutos en la PC de desarrollo
.\run.ps1 test
.\run.ps1 train
.\run.ps1 update
.\run.ps1 serve
```

`serve` abre <http://127.0.0.1:7070>. Las próximas veces, basta con `.\run.ps1 serve` (en una ventana nueva de
PowerShell, repite antes `Set-ExecutionPolicy`).

Si las fuentes cambiaron, tus resultados pueden ser distintos a los publicados aquí. La
[guía de uso](docs/uso.md) explica todos los comandos y la solución de problemas.

## Resultados

Prueba final con **324 partidos** de Clausura 2026 y Apertura 2026. Se ejecutó **una sola vez**, y después no se ajustó
el modelo ni las reglas. En log loss, menos es mejor.

| | Log loss | Aciertos |
|---|---:|---:|
| **Mercado (solo cuotas)** | **1.0265** | **49.1%** |
| Modelo + cuotas | 1.0426 | 48.1% |
| Modelo elegido (regresión logística) | 1.0677 | 46.9% |
| Frecuencia histórica | 1.0952 | 41.4% |

- **El mercado fue mejor que el modelo.** La diferencia de log loss fue de +0.0412, con un intervalo del 95% de +0.0149
  a +0.0693.
- **La ventaja del modelo sobre la frecuencia histórica no quedó demostrada:** −0.0274, de −0.0754 a +0.0242.
- **El valor frente a las cuotas tampoco quedó demostrado:** el ROI simulado fue de −17.4%, de −36.8% a +2.9%.

[Modelos y evaluación](docs/modelos.md) explica el método, los resultados de las sugerencias y las limitaciones. El
[resumen completo de la prueba](reports/history/test-final-resumen.json) (`test-final-resumen.json`) incluye todas las
métricas, sin los resultados partido por partido.

## Capturas

| Análisis de un partido | Tabla general |
|---|---|
| ![Análisis de un partido](docs/img/partido.png) | ![Tabla general](docs/img/tabla.png) |

| Rendimiento | Celular (tamaño simulado) |
|---|---|
| ![Resultados de la prueba final](docs/img/rendimiento.png) | <img src="docs/img/movil.png" alt="Portada en tamaño de celular" width="260"> |

Las capturas son del 30 de noviembre de 2026. Las playeras son dibujos genéricos con colores aproximados; no
reproducen uniformes ni escudos oficiales.

## Documentación

| Guía | Contenido |
|---|---|
| [Uso](docs/uso.md) | Instalación, web, comandos, actualización automática y solución de problemas |
| [Datos](docs/datos.md) | Fuentes, reglas de limpieza, archivos, equipos y licencias |
| [Modelos y evaluación](docs/modelos.md) | Variables, modelos, validación, resultados, sugerencias y limitaciones |
| [Arquitectura](docs/arquitectura.md) | Componentes, flujo de datos, API local, seguridad y pruebas |

## Tecnología

Java 21, [Tribuo](https://github.com/oracle/tribuo) 4.3.2 (incluye XGBoost), Apache Commons Math, Javalin, Jackson,
Picocli y JUnit 5. La web usa HTML, CSS y JavaScript, sin frameworks ni recursos externos. Elo y Dixon-Coles están
implementados en el proyecto.

## Fuentes y licencia

Los datos provienen de [football-data.co.uk](https://www.football-data.co.uk/mexico.php),
[openfootball](https://github.com/openfootball/world) (CC0),
[Wikipedia en español](https://es.wikipedia.org/) (CC BY-SA) y [The Odds API](https://the-odds-api.com/). Cada fuente
tiene sus propias condiciones; consulta la [guía de datos](docs/datos.md#licencias-y-redistribución).

Este repositorio **todavía no tiene una licencia de software**. El código se puede consultar, pero no hay un permiso
general para reutilizarlo.

Proyecto independiente, sin relación con la Liga MX ni con los clubes.
