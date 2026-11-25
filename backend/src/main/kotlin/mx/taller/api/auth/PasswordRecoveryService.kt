package mx.taller.api.auth

import mx.taller.api.domain.User
import mx.taller.api.domain.UserRepository
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Instant

/** Serializa emisión y consumo en la misma fila, también entre instancias de la API. */
@Service
class PasswordRecoveryService(private val users: UserRepository, private val encoder: PasswordEncoder) {
  /** Devuelve el destinatario después del commit; el controlador encola el correo fuera del bloqueo. */
  @Transactional
  fun issue(email: String, token: String): String? {
    val user = users.lockByEmail(email) ?: return null
    user.resetToken = digest(token)
    user.resetExpiresAt = Instant.now().plusSeconds(1800)
    users.save(user)
    return user.email
  }

  /** El bloqueo se mantiene hasta confirmar contraseña y eliminación del token juntas. */
  @Transactional
  fun reset(token: String, password: String): Boolean {
    val user = users.findByResetToken(digest(token)) ?: return false
    if (user.resetToken != digest(token) || user.resetExpiresAt?.isAfter(Instant.now()) != true) return false
    replacePassword(user, password)
    return true
  }

  /** Comprueba la clave actual bajo el mismo bloqueo que protege el restablecimiento. */
  @Transactional
  fun change(id: Long, currentPassword: String, password: String): Boolean {
    val user = users.lockById(id) ?: return false
    if (!encoder.matches(currentPassword, user.passwordHash)) return false
    replacePassword(user, password)
    return true
  }

  private fun replacePassword(user: User, password: String) {
    user.passwordHash = encoder.encode(password)
    user.resetToken = null
    user.resetExpiresAt = null
    users.save(user)
  }

  companion object {
    fun digest(token: String): String = MessageDigest.getInstance("SHA-256")
      .digest(token.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
  }
}
