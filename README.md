# HIGA Resultados (Android)

App para consultar resultados de laboratorio en la intranet del HIGA a partir de una lista de DNI.

## Cómo se usa
1. **Acceso HIGA**: guardar usuario y contraseña (quedan cifrados en el celular).
2. Pegar los DNI, uno por línea. Las fechas vienen por defecto: últimos dos meses.
3. **Iniciar consultas**: la app busca cada DNI, abre cada orden, toca PDF y lee el informe.
4. Al terminar manda el mail solo con la planilla adjunta (si la Revisión diaria está activada; si no, abre el correo para tocar Enviar) (`resultados_higa_<fecha>_<hora>.xlsx`, una por tanda)
   y un **control por DNI**: ✔ si se leyeron todas sus órdenes derivadas (CEMA o centro de salud), ⚠ si falta alguna,
   si la lista tenía más páginas o si la consulta se frenó.
   Cuando la planilla está completa avisa con una notificación ("Planilla completa ✔").
   Si la sesión del HIGA se vence a mitad de camino, avisa, vuelve a entrar sola y sigue.
5. **Ver resultados descargados** abre la planilla.
   Mantenerlo apretado guarda `textos_informes_higa.txt` con el texto leído de cada informe (sirve para revisar la lectura; se borra al cerrar la app).

Al abrir y al cerrar la app se borra todo lo descargado (PDF, planilla, diagnósticos).

## Archivos del código (`higa/app/src/main/java/com/higa/resultados/`)
| Archivo | Qué hace |
|---|---|
| `MainActivity.kt` | Pantalla, botones, consulta automática, descargas, mail y limpieza |
| `LectorInforme.kt` | Lee el texto de cualquier informe del HIGA: apellido y nombre del paciente, y cada determinación (nombre, resultado, unidad, referencia) |
| `ArchivoResultados.kt` | Arma y guarda la planilla de cada tanda en Descargas |
| `PlanillaExcel.kt` | Escribe archivos de Excel (.xlsx) sin librerías extra |
| `ScriptsWeb.kt` | Los pequeños programas que completan formularios y tocan botones en la página del HIGA |
| `CredentialVault.kt` | Guarda usuario y contraseña cifrados |
| `Avisos.kt` | Notificaciones: sesión vencida, consulta frenada, planilla completa y revisión diaria |
| `RevisionDiaria.kt` | Alarma de lunes a viernes 6:00 y conexión con la hoja de pendientes |

## Versión para notebook (Windows)
Extensión para Edge o Chrome que hace lo mismo que la app: ver [`notebook/INSTALAR.md`](notebook/INSTALAR.md).

## Revisión diaria (lunes a viernes 6:00)
La app se abre sola, pide a la hoja de Google "Resultados pendientes" (columnas `dni` y `fecha`)
los DNI pendientes y busca cada uno desde su fecha hasta hoy. Un DNI está **completo** cuando
todas sus órdenes derivadas (CEMA o centro de salud) están en **FIN**, **VALIDADO** o **LIBERADO**: solo esos se descargan.
Al terminar, la hoja pasa los completos a la pestaña "Completos" (con la fecha), guarda la
planilla en la carpeta de Drive "HIGA Resultados" y la manda por mail.
Los que siguen en proceso quedan en la hoja para el día siguiente.

La conexión con la hoja es un Apps Script: código e instalación en [`apps-script/`](apps-script/INSTALAR.md).
En la app: botón **Revisión diaria** → pegar el enlace `/exec` y el mail → **Activar**.


## Firma de la app
La app se firma siempre con `higa/app/firma-higa.keystore` (configurado en `higa/app/build.gradle.kts`).
Así cada versión nueva se instala encima de la anterior sin desinstalar, se compile donde se compile.
No borrar ni reemplazar ese archivo: con otra clave, el celular obliga a desinstalar la app.
