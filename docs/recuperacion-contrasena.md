# Recuperación de contraseña: respuesta pública y entrega pendiente

## Contrato implementado

`POST /api/auth/forgot-password` es público. Para correos sintácticamente válidos,
existentes o inexistentes, responde HTTP 200 con la misma estructura y contenido:

```json
{"message":"Si existe una cuenta, recibirás instrucciones de recuperación."}
```

No devuelve `developmentToken`, tokens, datos de usuario ni contraseñas. Las entradas
inválidas siguen sujetas a la validación de la API. Los fallos de infraestructura no
se ocultan como solicitudes procesadas correctamente.

Se genera un token aleatorio en ambas rutas; solo se guarda si existe el usuario.
Cada solicitud para una cuenta existente sustituye el token anterior y mantiene la
caducidad de 30 minutos. No se agregan logs de cuerpos, tokens ni contraseñas.

El procesamiento tiene un mínimo común de 300 ms medido con reloj monotónico,
descontando el tiempo dedicado a consultar y guardar. Esto reduce diferencias
evidentes en condiciones normales; no es una garantía de tiempo constante. Si la
base de datos supera ese mínimo, pueden reaparecer diferencias. La espera ocupa un
hilo de petición y respeta interrupciones del servidor.

## Frontend actual, sin modificaciones

En `frontend/src/App.vue`, `submitForgot()` lee `data.developmentToken`, lo copia
a `reset.token` y activa el bloque de modo desarrollo cuando recibe un valor.
Al faltar el campo, usa una cadena vacía y muestra el mensaje genérico; ya no ofrece
el acceso al formulario mediante ese bloque. `submitReset()` sigue enviando token
y nueva contraseña a `/api/auth/reset-password`.

La recuperación no está completa para el usuario final: aún no se envía correo y
el token no se entrega por ningún canal. No debe recuperarse desde la base de datos
ni exponerse en logs o respuestas como solución alternativa.

## Adaptaciones posteriores para correo

- Implementar una entrega por correo separada de la respuesta HTTP, manteniendo
  idéntica la respuesta pública incluso ante problemas de entrega. No configurar
  SMTP ni credenciales en esta fase.
- Construir enlaces con un origen HTTPS fijo y autorizado, nunca desde un `Host`
  proporcionado por el solicitante. Evitar registrar enlaces completos y tokens.
- Retirar del frontend `devToken`, la lectura de `developmentToken` y el bloque
  de desarrollo. Mostrar la misma confirmación para cualquier correo válido.
- Incorporar la entrada desde el enlace de correo al formulario de nueva contraseña,
  mantener el token solo en memoria, retirarlo de la URL y evitar su envío a
  analítica, logs o recursos externos. Manejar token inválido, usado o vencido.
- Mantener la caducidad y el uso único; evaluar guardar únicamente el hash del token
  y revocar sesiones después del cambio de contraseña. Actualmente el token de
  recuperación se guarda en claro y el cambio no revoca las sesiones existentes.
- Antes de producción, limitar solicitudes de recuperación y medir ambas rutas con
  base de datos realista. El límite actual de Nginx solo cubre el login. Evaluar
  procesamiento asíncrono para evitar que la persistencia y el envío afecten a la
  latencia pública y para no retener hilos durante la espera.

## Pruebas

`AuthSecurityTest` conserva los siete casos de login y autorización y añade cinco:
igualdad de respuestas y ausencia de secretos en respuesta/logs, caducidad y
sustitución del token, ausencia de escrituras para cuentas inexistentes, mínimo de
tiempo común y rechazo de token vencido. Usa MockMvc y repositorios simulados, sin
base de datos ni envío de correo. La prueba temporal comprueba el mínimo, no una
equivalencia estadística de latencias bajo carga.
