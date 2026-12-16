# HIGA Resultados — versión para notebook

Extensión para Edge / Chrome que hace lo mismo que la app de Android. Instalación y uso: [INSTALAR.md](INSTALAR.md).

| Archivo (`extension/`) | Qué hace |
|---|---|
| `panel.html`, `panel.css`, `panel.js` | Pantalla y consulta automática (búsqueda, órdenes, PDF, planilla, mail) |
| `scripts-higa.js` | Los scripts que tocan la página del HIGA (los mismos de `ScriptsWeb.kt`) |
| `lector.js` | Lee el texto del informe (misma lógica que `LectorInforme.kt`) |
| `texto-pdf.js` | Arma el texto del PDF renglón por renglón (como PDFBox ordenado por posición) |
| `planilla.js` | Escribe la planilla .xlsx (mismas columnas que la app) |
| `lib/` | pdf.js (lectura de PDF, licencia Apache 2.0) e íconos |

Si se cambia la lógica de lectura o los scripts en la app de Android, hay que cambiarlos también acá.
