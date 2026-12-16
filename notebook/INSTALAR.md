# HIGA Resultados para notebook (Windows)

Hace lo mismo que la app del celular: consulta una lista de DNI en la intranet del HIGA,
lee los informes de las órdenes **PLANTA · DERIVACION** del **CEMA GRAL. PUEYRREDON** o de un
**CENTRO DE SALUD**, arma la planilla de Excel y prepara el mail.

Es una **extensión** para **Microsoft Edge** (viene con Windows) o **Google Chrome**.

## Instalar (una sola vez)

1. Descomprimí `HIGA-Resultados-notebook.zip` en una carpeta que no vayas a borrar,
   por ejemplo `Documentos\HIGA Resultados`. (Clic derecho → **Extraer todo**.)
2. Abrí el navegador y entrá a:
   - **Edge:** escribí `edge://extensions` en la barra de direcciones.
   - **Chrome:** escribí `chrome://extensions`.
3. Activá **Modo de desarrollador** (en Edge está abajo a la izquierda; en Chrome arriba a la derecha).
4. Tocá **Cargar desempaquetada** (Chrome: **Cargar descomprimida**) y elegí la carpeta `extension`
   que quedó adentro de la que descomprimiste.
5. Para tenerla a mano: tocá el ícono de rompecabezas 🧩 de la barra y fijá **HIGA Resultados** 📌.

Si el navegador muestra un aviso sobre extensiones en modo de desarrollador, cerralo: es normal
para extensiones que no vienen de la tienda.

## Usar

1. Tocá el ícono de **HIGA Resultados**: se abre el panel.
2. **Abrir intranet del HIGA** → ingresá con tu usuario y contraseña como siempre.
3. Pegá los DNI, revisá las fechas y tocá **Iniciar consultas**.
   El panel queda a la izquierda y la intranet a la derecha. **No minimices el panel** mientras consulta.
4. Al terminar, la planilla `resultados_higa_<fecha_hora>.xlsx` queda en **Descargas**, se abre la
   carpeta y el mail (Gmail, Outlook o el programa de correo, según elijas) con el texto listo:
   **arrastrá la planilla al mail** y tocá Enviar.

- Si la sesión del HIGA se vence en el medio, la consulta se pone en pausa y avisa: volvé a ingresar
  en la ventana de la intranet y sigue sola desde ese DNI.
- **Detener** frena la consulta y arma la planilla con lo leído hasta ese momento.
- El control por DNI (✔ / ⚠) es el mismo que en el celular. Los ⚠ hay que revisarlos a mano.
- Los informes en PDF no se guardan: se leen y se descartan. Solo queda la planilla.
  La planilla tiene datos de pacientes: borrala de Descargas cuando ya no la necesites.

## Actualizar a una versión nueva

Reemplazá el contenido de la carpeta `extension` por el nuevo y, en `edge://extensions`
(o `chrome://extensions`), tocá el botón de **recargar** ↻ de HIGA Resultados.
