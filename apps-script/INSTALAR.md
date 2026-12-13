# Conectar la hoja "Resultados pendientes" con la app

1. Abrí la hoja en la computadora → **Extensiones → Apps Script**.
2. Borrá lo que haya en `Código.gs`, pegá todo el contenido de `Codigo.gs` y tocá **Guardar** (💾).
3. **Implementar → Nueva implementación** → ⚙ tipo **Aplicación web**:
   - Ejecutar como: **Yo**
   - Quién tiene acceso: **Cualquier usuario**
   - **Implementar** → **Autorizar acceso** → elegí tu cuenta.
     Si aparece "Google no verificó esta app": **Configuración avanzada → Ir a … (no seguro)** → **Permitir**
     (es tu propio script; pide permiso para la hoja, Drive y mandar mails a tu nombre).
4. Copiá la **URL de la aplicación web** (termina en `/exec`) y mandátela al celular.
5. En la app: **Revisión diaria** → pegá el enlace y el mail → **Activar**.
   Si lo pide, permití **Alarmas y recordatorios** y tocá **Permitir que se abra sola**
   ("Mostrar sobre otras apps").
6. Probá: **Probar en 2 minutos** y bloqueá el celular.

Seguridad: el enlace solo funciona con la clave que recibe la primera app que se vincula.
Para vincular otro celular: en la hoja, menú **HIGA → Desvincular la app**, y activar de nuevo.
Si cambiás el código, usá **Implementar → Administrar implementaciones → ✏ → Nueva versión**
(así el enlace no cambia).
