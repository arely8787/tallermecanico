package mx.taller.api.security

import mx.taller.api.domain.Role
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64

/** Sesiones opacas en memoria: solo hashes, con operaciones atómicas respecto al logout. */
@Component
class TokenService(private val clock: Clock = Clock.systemUTC()) {
  private data class Session(
    val userId: Long, val role: Role, val credential: String,
    val createdAt: Instant, val lastActivity: Instant
  )
  private val sessions = HashMap<String, Session>()

  /** El token en claro solo sale hacia el cliente; nunca se conserva como clave ni valor. */
  @Synchronized
  fun create(userId: Long, role: Role, passwordHash: String): String {
    val bytes = ByteArray(32)
    SecureRandom().nextBytes(bytes)
    val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    val now = clock.instant()
    sessions[hash(token)] = Session(userId, role, hash(passwordHash), now, now)
    return token
  }

  /** Consulta preliminar sin renovar actividad; la renovación exige validar la contraseña vigente. */
  @Synchronized
  fun lookup(token: String): Pair<Long, Role>? {
    val key = hash(token)
    val session = sessions[key] ?: return null
    if (expired(session, clock.instant())) { sessions.remove(key); return null }
    return session.userId to session.role
  }

  /** Solo actualiza una entrada todavía existente; jamás recrea una sesión revocada. */
  @Synchronized
  fun isCurrent(token: String, passwordHash: String): Boolean {
    val key = hash(token)
    val session = sessions[key] ?: return false
    val now = clock.instant()
    if (expired(session, now) || session.credential != hash(passwordHash)) {
      sessions.remove(key)
      return false
    }
    sessions[key] = session.copy(lastActivity = maxOf(now, session.lastActivity))
    return true
  }

  @Synchronized
  fun revoke(token: String) { sessions.remove(hash(token)) }

  /** Limpieza cada minuto; la autenticación rechaza vencidas sin esperar a esta tarea. */
  @Scheduled(fixedDelay = 60_000)
  @Synchronized
  fun removeExpired() {
    val now = clock.instant()
    sessions.entries.removeIf { expired(it.value, now) }
  }

  private fun expired(session: Session, now: Instant): Boolean =
    !now.isBefore(session.lastActivity.plus(Duration.ofMinutes(30))) ||
      !now.isBefore(session.createdAt.plus(Duration.ofHours(8)))

  private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
