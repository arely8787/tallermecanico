/** Permite limpiar la sesión local tras revocación o un 401 (sesión ya inválida); no persiste ni registra el token. */
export async function revokeSession(token: string, request: typeof fetch = fetch): Promise<void> {
  const response = await request('/api/auth/logout', {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}` },
    signal: AbortSignal.timeout(10_000),
  })
  if (!response.ok && response.status !== 401) throw new Error('No se pudo cerrar la sesión. Inténtalo de nuevo.')
}
