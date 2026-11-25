/** Retira el fragmento sensible del historial antes de utilizarlo; no persiste ni registra el token. */
export function consumeRecoveryToken(
  location: Pick<Location, 'hash' | 'pathname' | 'search'>,
  history: Pick<History, 'replaceState' | 'state'>,
): string | null {
  const params = new URLSearchParams(location.hash.slice(1))
  if (!params.has('resetToken')) return null
  const token = params.get('resetToken') || ''
  history.replaceState(history.state, '', location.pathname + location.search)
  return /^[A-Za-z0-9_-]{43}$/.test(token) ? token : ''
}
