package mx.taller.api.auth

import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import mx.taller.api.domain.*
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.web.bind.annotation.*
import org.springframework.security.access.prepost.PreAuthorize
import mx.taller.api.security.TokenService
import java.security.SecureRandom
import java.util.*
import java.util.concurrent.TimeUnit

data class LoginRequest(@field:Email val email: String, @field:NotBlank val password: String)
data class ForgotRequest(@field:Email val email: String)
data class ResetRequest(@field:NotBlank val token: String, @field:Size(min=8) val password: String)
data class ChangePasswordRequest(@field:NotBlank val currentPassword: String, @field:Size(min=8) val password: String)
data class AssignRoleRequest(val role: Role, val status: UserStatus = UserStatus.ACTIVE)
data class CreateEmployeeRequest(@field:NotBlank val name: String, @field:Email val email: String, @field:Size(min=8) val password: String, val role: Role)

@RestController @RequestMapping("/api")
class AuthController(private val users: UserRepository, private val employeeFacade: UserFacade, private val encoder: PasswordEncoder, private val tokens: TokenService, private val recoveryMail: RecoveryMail, private val passwords: PasswordRecoveryService) {
  @PostMapping("/auth/login") fun login(@Valid @RequestBody body: LoginRequest): ResponseEntity<Any> {
    val user = users.findByEmail(body.email.lowercase()) ?: return unauthorized()
    if (!encoder.matches(body.password, user.passwordHash)) return unauthorized()
    if (user.status != UserStatus.ACTIVE) return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("message" to if (user.status == UserStatus.SUSPENDED) "Tu cuenta está suspendida. Contacta al administrador." else "Tu cuenta está pendiente de aprobación o fue deshabilitada."))
    val token=tokens.create(user.id!!, user.role, user.passwordHash)
    return ResponseEntity.ok(mapOf("token" to token, "user" to mapOf("id" to user.id, "name" to user.name, "email" to user.email, "role" to user.role)))
  }
  /** Revoca únicamente el bearer presentado; idempotente, incluso si ya expiró. */
  @PostMapping("/auth/logout") fun logout(@RequestHeader(value = "Authorization", required = false) authorization: String?): ResponseEntity<Void> {
    authorization?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.let(tokens::revoke)
    return ResponseEntity.noContent().build()
  }
  /**
   * Responde HTTP 200 con el mismo mensaje para cualquier correo válido, sin exponer tokens.
   * Genera aleatoriedad en ambas rutas y compensa el tiempo de procesamiento hasta un mínimo
   * común para reducir la enumeración por latencia; no garantiza tiempo constante bajo carga.
   * Solo el hash del token se conserva internamente durante 30 minutos. La entrega SMTP se encola sin alterar la respuesta pública.
   */
  @PostMapping("/auth/forgot-password") fun forgot(@Valid @RequestBody body: ForgotRequest): ResponseEntity<Any> {
    val started = System.nanoTime()
    try {
      val token = randomToken()
      val recipient = passwords.issue(body.email.lowercase(), token)
      if (recipient != null) recoveryMail.send(recipient, token)
      return ResponseEntity.ok(mapOf("message" to "Si existe una cuenta, recibirás instrucciones de recuperación."))
    } finally {
      awaitRecoveryResponse(started)
    }
  }
  @PostMapping("/auth/reset-password") fun reset(@Valid @RequestBody body: ResetRequest): ResponseEntity<Any> {
    if (!passwords.reset(body.token, body.password)) return ResponseEntity.badRequest().body(mapOf("message" to "Token inválido o expirado"))
    return ResponseEntity.ok(mapOf("message" to "Contraseña actualizada. Ya puedes iniciar sesión."))
  }
  /** Cambia la contraseña autenticada y revoca sesiones y enlaces anteriores. */
  @PostMapping("/account/password") fun changePassword(@Valid @RequestBody body: ChangePasswordRequest,
    authentication: org.springframework.security.core.Authentication): ResponseEntity<Any> {
    if (!passwords.change(actorId(authentication), body.currentPassword, body.password))
      return ResponseEntity.badRequest().body(mapOf("message" to "No se pudo cambiar la contraseña"))
    return ResponseEntity.ok(mapOf("message" to "Contraseña actualizada. Inicia sesión de nuevo."))
  }
  @PreAuthorize("hasRole('ADMIN')") @PostMapping("/users") fun createEmployee(@Valid @RequestBody body: CreateEmployeeRequest): ResponseEntity<Any> {
    if (body.role !in STAFF_ROLES) return ResponseEntity.badRequest().body(mapOf("message" to "Solo puedes crear los roles de empleado autorizados"))
    val email = body.email.trim().lowercase()
    if (users.findByEmail(email) != null) return ResponseEntity.status(HttpStatus.CONFLICT).body(mapOf("message" to "El correo ya está registrado"))
    val employee = users.save(User(name = body.name.trim(), email = email, passwordHash = encoder.encode(body.password), role = body.role, status = UserStatus.ACTIVE))
    return ResponseEntity.status(HttpStatus.CREATED).body(mapOf("id" to employee.id, "message" to "Empleado creado correctamente"))
  }
  @PreAuthorize("hasRole('ADMIN')") @GetMapping("/users") fun list() = employeeFacade.listEmployees().map { mapOf("id" to it.id, "name" to it.name, "email" to it.email, "role" to it.role, "status" to it.status) }
  @PreAuthorize("hasRole('ADMIN')") @PatchMapping("/users/{id}/role") fun assign(@PathVariable id: Long, @RequestBody body: AssignRoleRequest): ResponseEntity<Any> {
    if (body.role !in STAFF_ROLES) return ResponseEntity.badRequest().body(mapOf("message" to "Solo puedes asignar roles de empleado autorizados"))
    val user=users.findById(id).orElse(null) ?: return ResponseEntity.notFound().build()
    user.role=body.role; user.status=body.status; users.save(user); return ResponseEntity.ok(mapOf("message" to "Rol actualizado"))
  }
  @PreAuthorize("hasRole('ADMIN')") @PatchMapping("/users/{id}/estatus") fun toggleStatus(@PathVariable id: Long, authentication: org.springframework.security.core.Authentication) = employeeFacade.toggleStatus(id, actorId(authentication)).view()
  @PreAuthorize("hasRole('ADMIN')") @DeleteMapping("/users/{id}") fun delete(@PathVariable id: Long, authentication: org.springframework.security.core.Authentication): ResponseEntity<Void> { employeeFacade.delete(id, actorId(authentication)); return ResponseEntity.noContent().build() }
  private fun actorId(authentication: org.springframework.security.core.Authentication): Long = authentication.principal as? Long ?: throw IllegalStateException("Usuario autenticado inválido")
  private fun User.view() = mapOf("id" to id, "name" to name, "email" to email, "role" to role, "status" to status)
  private fun unauthorized(): ResponseEntity<Any> = ResponseEntity.status(HttpStatus.UNAUTHORIZED).body<Any>(mapOf("message" to "Correo o contraseña incorrectos"))
  private fun randomToken(): String { val bytes=ByteArray(32); SecureRandom().nextBytes(bytes); return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) }
  /** Compensa el trabajo ya realizado, sin añadir una demora distinta según exista la cuenta. */
  private fun awaitRecoveryResponse(started: Long) {
    val minimum = TimeUnit.MILLISECONDS.toNanos(300)
    var remaining = minimum - (System.nanoTime() - started)
    while (remaining > 0) {
      try {
        TimeUnit.NANOSECONDS.sleep(remaining)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return
      }
      remaining = minimum - (System.nanoTime() - started)
    }
  }
  private companion object { val STAFF_ROLES = setOf(Role.GERENTE, Role.AUXILIAR, Role.MECANICO, Role.RECEPCIONISTA) }
}
