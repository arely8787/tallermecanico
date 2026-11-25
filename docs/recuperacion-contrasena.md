# Recuperación de contraseña mediante correo

## Contrato público

`POST /api/auth/forgot-password` sigue devolviendo HTTP 200 y el mismo JSON para
correos válidos existentes e inexistentes:

```json
{"message":"Si existe una cuenta, recibirás instrucciones de recuperación."}
```

Nunca devuelve `developmentToken` ni el token interno. Conserva el mínimo común
local de 300 ms, que no garantiza latencias idénticas con una base de datos lenta.
Las validaciones de entrada y los fallos de persistencia mantienen su tratamiento.

Para una cuenta existente guarda únicamente SHA-256 hexadecimal del token aleatorio, con caducidad de 30 minutos, y
encola el correo. Una nueva solicitud reemplaza el token anterior. El reset exitoso
borra token y vencimiento; el enlace no puede reutilizarse después de ese cambio.

## Entrega SMTP

`RecoveryMail` es el contrato sustituible y `SmtpRecoveryMail` su implementación.
Se usa Spring Boot Mail, STARTTLS obligatorio por defecto, autenticación SMTP y
límites de conexión, lectura y escritura de 5 segundos. El debug SMTP está apagado.
No se registran destinatarios, cuerpos, enlaces, tokens, claves ni excepciones SMTP.
Los errores se registran mediante mensajes genéricos sin adjuntar la excepción.

La cola en memoria admite 100 tareas, con 1–2 trabajadores. La entrega queda fuera
del hilo HTTP. Un rechazo por cola llena o error SMTP no modifica la respuesta
pública. No hay reintentos automáticos ni garantía de entrega: reiniciar el proceso
puede perder mensajes en cola. El usuario puede solicitar un nuevo enlace.

El enlace se construye exclusivamente con `RECOVERY_BASE_URL`; no se usa `Host`
ni cabeceras reenviadas. La URL no puede contener credenciales, query ni fragmento.
Se exige HTTPS; HTTP se admite únicamente para localhost/127.0.0.1 en desarrollo.
El token viaja en `#resetToken=...`: el navegador no envía el fragmento a Nginx.

## Variables de entorno

| Variable | Uso / valor por defecto |
| --- | --- |
| `RECOVERY_MAIL_ENABLED` | `false`. Activar con `true` únicamente tras configurar SMTP y el origen. |
| `RECOVERY_BASE_URL` | URL completa de la interfaz, por ejemplo `https://taller.example.test/`. Obligatoria al habilitar. Puede incluir el subdirectorio de la aplicación. |
| `SMTP_HOST` | Host SMTP; defecto `localhost`, sin envío si la recuperación está deshabilitada. |
| `SMTP_PORT` | Puerto, defecto `587`. |
| `SMTP_USERNAME` | Usuario SMTP, sin valor real de respaldo. |
| `SMTP_PASSWORD` | Credencial SMTP, sin valor real de respaldo. |
| `SMTP_FROM` | Remitente autorizado por el proveedor. Obligatorio al habilitar. |
| `SMTP_AUTH` | `true`; `false` solo para un servidor de pruebas local sin autenticación. |
| `SMTP_STARTTLS` | `true`; obliga STARTTLS. `false` solo para un servidor de pruebas local. |

`.env.example` contiene exclusivamente ejemplos y campos vacíos. No se modifica
`.env` ni se proporcionan credenciales reales. Spring Boot no lee automáticamente
el `.env` del repositorio: exportar estas variables en la terminal o cargarlas con
`EnvironmentFile` de systemd. Para Docker será necesario pasarlas explícitamente al
servicio API; esta tarea no cambia Compose ni despliega. La configuración propuesta
usa STARTTLS (587); no está configurada para TLS implícito (465).

## Frontend

`App.vue` conserva formularios, clases y estilos. Elimina la dependencia de
`developmentToken` y el bloque de modo desarrollo. Al abrir un enlace, el helper
`consumeRecoveryToken` valida el formato, elimina inmediatamente el fragmento con
`history.replaceState` y conserva el token solo en el estado del formulario.
También atiende cambios de fragmento con la aplicación abierta. El campo existente
de token queda enmascarado y de solo lectura. Al guardar se limpian token y claves.

El formulario existente presenta errores de enlace inválido o token vencido. Si se
recarga la página después de retirar el fragmento, es necesario volver a abrir el
correo. No hay persistencia en localStorage, sessionStorage ni cookies.

## Archivos modificados

- `backend/pom.xml`: Spring Boot Mail.
- `backend/src/main/kotlin/mx/taller/api/auth/AuthController.kt`: encolado después de guardar.
- `backend/src/main/kotlin/mx/taller/api/auth/RecoveryMail.kt`: SMTP, URL confiable y cola limitada.
- `backend/src/main/resources/application.yml`: variables de correo y tiempos límite.
- `backend/src/test/kotlin/mx/taller/api/auth/AuthSecurityTest.kt`: se conservan los 12 casos y se añade el flujo de reset de uso único; correo simulado.
- `backend/src/test/kotlin/mx/taller/api/auth/SmtpRecoveryMailTest.kt`: envío, fallos, cola, modo deshabilitado y URLs inválidas con transporte simulado.
- `frontend/src/App.vue`: entrada por enlace y eliminación del flujo de desarrollo.
- `frontend/src/utils/recoveryLink.ts`: consumo seguro del fragmento.
- `frontend/tests/recoveryLink.test.mjs`: pruebas del enlace con Node 24, sin dependencias adicionales.
- `.env.example` y este documento: configuración sin secretos y límites conocidos.

## Verificación y pendientes

Ejecutar `mvn -B -ntp test` en backend. No se usa una base real ni se envía correo.
Para el helper frontend: `node tests/recoveryLink.test.mjs` (Node 24).
Resultado de la fase SMTP anterior: `mvn -B -ntp test` pasa con 23 pruebas (13 de autenticación,
incluidas las 12 anteriores, y 10 del servicio de correo), sin fallos ni errores.
Las 3 pruebas del helper pasan. El build del frontend (TypeScript y Vite) pasa;
la salida se generó en `backend/target/frontend-recovery`, sin modificar el sitio servido.

Quedan para operación: configurar y verificar el proveedor SMTP, remitente, dominio
HTTPS y entrega real. Mantener desactivado el debug de correo y no agregar logs de
cuerpos de autenticación, analítica ni scripts externos que capturen enlaces.
Limitar solicitudes de recuperación (el Nginx actual solo limita login) y evaluar
cola durable/reintentos. La entrega SMTP real sigue sin comprobarse.

## Endurecimiento: consumo y sesiones

REQ-001 → `PasswordRecoveryService`: emisión, restablecimiento y cambio autenticado
usan transacciones y bloqueo pesimista de la misma fila de usuario. El consumo
comprueba el hash y vencimiento después de adquirir el bloqueo; confirma el nuevo
BCrypt y borra hash y vencimiento en la misma transacción. Las solicitudes simultáneas
no pueden consumir el mismo enlace dos veces. Emitir otro enlace reemplaza el hash
anterior. Se conservan 30 minutos y BCrypt con coste 12.

REQ-002 → `TokenService` / `TokenFilter`: cada sesión opaca guarda una huella SHA-256
del hash BCrypt vigente al iniciar sesión. Cada petición protegida compara esa huella
con la contraseña actual leída de la base. Cambiarla o restablecerla invalida todas
las sesiones previas, incluida la que realiza el cambio, desde el commit. No se
cancelan peticiones ya autenticadas y en curso. Los tokens siguen siendo locales
a la instancia y se pierden al reiniciar, como antes; no se añade caché de credenciales.

REQ-003 → `POST /api/account/password`: requiere autenticación y JSON con
`currentPassword` y `password` (mínimo 8 caracteres). Devuelve 200 con mensaje de
volver a iniciar sesión; contraseña actual incorrecta devuelve 400 genérico y falta
de sesión válida devuelve 401. También invalida cualquier enlace de recuperación
pendiente. No se modifica el frontend en esta fase.

### Compatibilidad de datos

Se reutiliza `users.reset_token` exclusivamente para el hash; no cambia el esquema.
El script `backend/src/main/resources/db/migration/R__password_recovery_hash.sql`
invalida los tokens antiguos en claro. Es manual: el proyecto no ejecuta estos
scripts automáticamente. Para una futura actualización, detener todas las instancias
antiguas, ejecutar el script y arrancar la nueva versión. No mezclar versiones.
No se ejecutó el script ni se conectó a una base real durante esta tarea.

### Pruebas y archivos de esta fase

Los 23 casos anteriores se conservan; sus fixtures se adaptan al almacenamiento
hash y al servicio transaccional, sin relajar expectativas HTTP. Se añaden casos
HTTP para cambio y restablecimiento, rechazo de clave actual incorrecta, login con
la nueva contraseña, rechazo de la anterior y rechazo de ambas sesiones anteriores.
`PasswordRecoveryPersistenceTest` usa una base H2 temporal y JPA real para tokens
válidos, inválidos, expirados, reutilizados, reemplazados y cuatro consumos simultáneos.
No usa MySQL, SMTP real ni SeedData. Los bloqueos se comprueban en H2; queda pendiente
validar el mismo escenario en una instancia MySQL de pruebas antes del despliegue.

Archivos de esta fase: `AuthController.kt`, nuevo `PasswordRecoveryService.kt`,
`domain/User.kt`, `security/SecurityConfig.kt`, `AuthSecurityTest.kt`, nuevo
`PasswordRecoveryPersistenceTest.kt`, `backend/pom.xml` (H2 solo en test), script SQL
anterior y este documento. Los cambios SMTP/frontend de la fase previa se conservan.

Resultado del endurecimiento: `mvn -B -ntp test` termina con BUILD SUCCESS,
29 pruebas, 0 fallos, 0 errores y 0 omitidas: 16 de autenticación HTTP, 10 de correo
y 3 de persistencia/concurrencia. Incluye los 23 casos anteriores. Los datos de
prueba son ficticios y la base H2 es efímera. Sin Docker, despliegue, commit ni push.

## Sesiones opacas: hash, vencimiento y logout

REQ-SES-001: `security/TokenService.kt` conserva únicamente SHA-256 del bearer como
clave del mapa en memoria. El token en claro solo se genera para entregarlo en el
login y se recibe temporalmente al validar una petición; no se guarda ni se registra.
No hay JWT ni persistencia de sesiones en MySQL.

REQ-SES-002: cada entrada tiene creación y última actividad. Expira al alcanzar
30 minutos sin validación correcta o 8 horas desde su creación, lo que ocurra antes.
`lookup` no renueva actividad. La validación de la credencial vigente renueva solo
la inactividad, nunca la fecha de creación. Los roles se siguen leyendo del usuario
actual, y cambiar/restablecer contraseña sigue invalidando las sesiones anteriores.
Un reloj inyectable permite probar los límites exactos sin esperas reales.

REQ-SES-003: `POST /api/auth/logout` elimina el token presentado en `Authorization:
Bearer …` y devuelve 204 sin cuerpo. Es idempotente: sin token, token desconocido,
revocado o expirado también devuelve 204. Revoca solo esa sesión, no otros dispositivos.
El filtro rechaza el uso posterior del token en rutas protegidas con 401.

REQ-SES-004: creación, consulta, validación/renovación, revocación y limpieza usan
el mismo bloqueo en memoria. Una renovación solo modifica una entrada existente:
si logout la eliminó, no puede recrearla. Una petición que ya fue autenticada antes
del logout puede terminar; no se cancelan operaciones en curso. Cada minuto una
tarea programada elimina sesiones vencidas; el filtro aplica los límites sin esperar
la limpieza. Las sesiones siguen siendo locales a cada proceso y desaparecen al
reiniciar; no se añade soporte para compartir sesiones entre réplicas.

REQ-SES-005: `frontend/src/services/session.ts` envía el logout al backend. `App.vue`
limpia su sesión únicamente tras una respuesta exitosa. Ante un fallo de red/servidor
muestra el error existente y permite reintentar; el tiempo máximo de espera es de
10 segundos. Bloquea llamadas duplicadas mientras espera. No cambia clases, estilos
ni estructura visual. No persiste el token ni lo incluye en la URL.

### Archivos y verificación de sesiones

- `backend/src/main/kotlin/mx/taller/api/security/TokenService.kt`: servicio extraído, hash y ciclo de vida.
- `backend/src/main/kotlin/mx/taller/api/security/SecurityConfig.kt`: programación de limpieza y extracción estricta de Bearer.
- `backend/src/main/kotlin/mx/taller/api/auth/AuthController.kt`: logout idempotente.
- `backend/src/test/kotlin/mx/taller/api/security/TokenServiceTest.kt`: hash, límites exactos, actividad, limpieza, credenciales y concurrencia.
- `backend/src/test/kotlin/mx/taller/api/auth/AuthSecurityTest.kt`: logout HTTP y rechazo posterior, conservando los casos anteriores.
- `frontend/src/services/session.ts`, `frontend/src/App.vue` y `frontend/tests/session.test.mjs`: logout remoto y pruebas con fetch simulado.
- Este documento: requisitos, límites y resultados.

Las pruebas no usan una base real: repositorios simulados para HTTP, reloj controlado
para sesiones y H2 efímera para las pruebas previas de recuperación. El frontend se
compila en `backend/target/frontend-session-security`, sin reemplazar el sitio servido.

Resultado de esta fase: `mvn -B -ntp test` termina con BUILD SUCCESS: 41 pruebas,
0 fallos, 0 errores, 0 omitidas. Incluye los 29 casos anteriores más 10 del ciclo
de vida de sesiones y 2 de logout HTTP. Las 3 pruebas del servicio frontend de
logout y las 3 del enlace de recuperación pasan con Node 24. `npm run build --
--outDir ../backend/target/frontend-session-security` pasa (TypeScript y Vite).
No se reconstruyó Docker ni se hizo commit, push o despliegue.
