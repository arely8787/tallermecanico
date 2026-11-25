/** Confirma la revocación remota antes de borrar la sesión local; no persiste ni registra el token. */
export async function revokeSession(token: string, request: typeof fetch = fetch): Promise<void> {
  const response = await request('/api/auth/logout', {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}` },
    signal: AbortSignal.timeout(10_000),
  })
  if (!response.ok) throw new Error('No se pudo cerrar la sesión. Inténtalo de nuevo.')
}
