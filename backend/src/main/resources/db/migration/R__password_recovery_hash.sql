-- Ejecutar manualmente, con la API antigua detenida, antes de activar la versión nueva.
-- Invalida tokens antiguos en claro; el nuevo formato SHA-256 usa 64 caracteres hexadecimales.
-- Idempotente: no elimina hashes de recuperación emitidos por la versión nueva.
UPDATE users
SET reset_token = NULL, reset_expires_at = NULL
WHERE reset_token IS NOT NULL
  AND reset_token NOT REGEXP '^[0-9a-f]{64}$';
