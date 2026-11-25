package mx.taller.api.auth

import com.fasterxml.jackson.databind.ObjectMapper
import mx.taller.api.domain.Role
import mx.taller.api.domain.User
import mx.taller.api.domain.UserFacade
import mx.taller.api.domain.UserRepository
import mx.taller.api.domain.UserStatus
import mx.taller.api.security.SecurityConfig
import mx.taller.api.security.TokenFilter
import mx.taller.api.security.TokenService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.verify
import org.mockito.Mockito.never
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.Optional
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.mockito.Mockito.verifyNoMoreInteractions

/**
 * Verifica el contrato HTTP con la seguridad real y un repositorio simulado.
 * El slice MVC no carga JPA, conexiones, migraciones ni datos iniciales.
 * Comprueba también la respuesta uniforme de recuperación sin revelar credenciales.
 */
@WebMvcTest(controllers = [AuthController::class])
@ContextConfiguration(classes = [
  AuthController::class, UserFacade::class, SecurityConfig::class,
  TokenFilter::class, TokenService::class
])
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ExtendWith(OutputCaptureExtension::class)
class AuthSecurityTest {
  @Autowired private lateinit var mvc: MockMvc
  @Autowired private lateinit var mapper: ObjectMapper
  @Autowired private lateinit var encoder: PasswordEncoder
  @Autowired private lateinit var tokens: TokenService
  @MockitoBean private lateinit var users: UserRepository

  @Test
  fun loginCorrectoDevuelveTokenValido() {
    val user = user(Role.ADMIN)
    `when`(users.findByEmail(user.email)).thenReturn(user)

    val response = mvc.perform(post("/api/auth/login")
      .contentType(MediaType.APPLICATION_JSON)
      .content(mapper.writeValueAsString(mapOf("email" to user.email, "password" to PASSWORD))))
      .andExpect(status().isOk)
      .andExpect(jsonPath("$.user.id").value(user.id))
      .andExpect(jsonPath("$.user.role").value("ADMIN"))
      .andExpect(jsonPath("$.user.passwordHash").doesNotExist())
      .andReturn().response

    val token = mapper.readTree(response.contentAsString).get("token").asText()
    assertThat(token).isNotBlank()
    assertThat(tokens.lookup(token)).isEqualTo(user.id!! to Role.ADMIN)
  }

  @Test
  fun loginConContrasenaIncorrectaDevuelve401() {
    val user = user(Role.ADMIN)
    `when`(users.findByEmail(user.email)).thenReturn(user)
    mvc.perform(post("/api/auth/login")
      .contentType(MediaType.APPLICATION_JSON)
      .content(mapper.writeValueAsString(mapOf("email" to user.email, "password" to "incorrecta-ficticia"))))
      .andExpect(status().isUnauthorized)
      .andExpect(jsonPath("$.token").doesNotExist())
  }

  @Test
  fun loginConCorreoDesconocidoDevuelve401() {
    mvc.perform(post("/api/auth/login")
      .contentType(MediaType.APPLICATION_JSON)
      .content(mapper.writeValueAsString(mapOf("email" to "ausente@example.test", "password" to PASSWORD))))
      .andExpect(status().isUnauthorized)
      .andExpect(jsonPath("$.token").doesNotExist())
  }

  @Test
  fun accesoSinTokenDevuelve401() {
    mvc.perform(get("/api/users"))
      .andExpect(status().isUnauthorized)
    verifyNoInteractions(users)
  }

  @Test
  fun accesoConTokenInvalidoDevuelve401() {
    mvc.perform(get("/api/users").header("Authorization", "Bearer token-ficticio-no-registrado"))
      .andExpect(status().isUnauthorized)
    verifyNoInteractions(users)
  }

  @Test
  fun accesoConRolInsuficienteDevuelve403() {
    mvc.perform(get("/api/users").header("Authorization", bearer(Role.CLIENTE)))
      .andExpect(status().isForbidden)
    verify(users, never()).findAll()
  }

  @Test
  fun accesoConRolAdminDevuelveUsuarios() {
    val authorization = bearer(Role.ADMIN)
    `when`(users.findAll()).thenReturn(listOf(user(Role.MECANICO)))
    mvc.perform(get("/api/users").header("Authorization", authorization))
      .andExpect(status().isOk)
      .andExpect(jsonPath("$[0].role").value("MECANICO"))
      .andExpect(jsonPath("$[0].passwordHash").doesNotExist())
    verify(users).findAll()
  }

  @Test
  fun recuperacionRespondeIgualSinExponerTokenParaAmbosCorreos(output: CapturedOutput) {
    val user = user(Role.CLIENTE)
    `when`(users.findByEmail(user.email)).thenReturn(user)
    val existing = forgot(user.email)
    val absent = forgot("ausente@example.test")

    assertThat(existing.status).isEqualTo(absent.status)
    assertThat(existing.contentType).isEqualTo(absent.contentType)
    assertThat(existing.contentAsString).isEqualTo(absent.contentAsString)
    assertThat(mapper.readTree(existing.contentAsString).fieldNames().asSequence().toList())
      .containsExactly("message")
    val internalToken = requireNotNull(user.resetToken)
    assertThat(existing.contentAsString).doesNotContain(internalToken)
    assertThat(absent.contentAsString).doesNotContain(internalToken)
    assertThat(output.all).doesNotContain(internalToken, PASSWORD, user.passwordHash)
  }

  @Test
  fun recuperacionConservaCaducidadDeTreintaMinutosYReemplazaToken() {
    val user = user(Role.CLIENTE)
    user.resetToken = "token-anterior-ficticio"
    `when`(users.findByEmail(user.email)).thenReturn(user)
    val before = Instant.now()
    forgot(user.email)
    val after = Instant.now()

    assertThat(user.resetToken).isNotBlank().isNotEqualTo("token-anterior-ficticio")
    assertThat(user.resetExpiresAt).isBetween(
      before.plus(30, ChronoUnit.MINUTES), after.plus(30, ChronoUnit.MINUTES))
    verify(users).save(user)
  }

  @Test
  fun recuperacionDeCorreoInexistenteNoCreaNiGuardaUsuario() {
    forgot("ausente@example.test")
    verify(users).findByEmail("ausente@example.test")
    verifyNoMoreInteractions(users)
  }

  @Test
  fun recuperacionAplicaEsperaMinimaEnAmbasRutas() {
    val user = user(Role.CLIENTE)
    `when`(users.findByEmail(user.email)).thenReturn(user)
    // Solo un límite inferior: no depende de la velocidad ni de la carga del equipo de CI.
    for (email in listOf(user.email, "ausente@example.test")) {
      val started = System.nanoTime()
      forgot(email)
      assertThat(System.nanoTime() - started).isGreaterThanOrEqualTo(TimeUnit.MILLISECONDS.toNanos(300))
    }
  }

  @Test
  fun resetRechazaTokenCaducado() {
    val user = user(Role.CLIENTE)
    user.resetToken = "token-vencido-ficticio"
    user.resetExpiresAt = Instant.now().minusSeconds(1)
    `when`(users.findByResetToken(user.resetToken!!)).thenReturn(user)
    mvc.perform(post("/api/auth/reset-password")
      .contentType(MediaType.APPLICATION_JSON)
      .content(mapper.writeValueAsString(mapOf("token" to user.resetToken, "password" to PASSWORD))))
      .andExpect(status().isBadRequest)
      .andExpect(jsonPath("$.developmentToken").doesNotExist())
      .andExpect(jsonPath("$.token").doesNotExist())
    verify(users, never()).save(user)
  }

  private fun forgot(email: String) = mvc.perform(post("/api/auth/forgot-password")
    .contentType(MediaType.APPLICATION_JSON)
    .content(mapper.writeValueAsString(mapOf("email" to email))))
    .andExpect(status().isOk)
    .andExpect(content().json("""{"message":"Si existe una cuenta, recibirás instrucciones de recuperación."}"""))
    .andExpect(jsonPath("$.developmentToken").doesNotExist())
    .andExpect(jsonPath("$.token").doesNotExist())
    .andReturn().response

  private fun bearer(role: Role): String {
    val user = user(role)
    `when`(users.findById(user.id!!)).thenReturn(Optional.of(user))
    return "Bearer ${tokens.create(user.id!!, role)}"
  }

  private fun user(role: Role) = User(
    id = 101L, name = "Persona de prueba", email = "prueba@example.test",
    passwordHash = encoder.encode(PASSWORD), role = role, status = UserStatus.ACTIVE
  )

  private companion object {
    // Credencial ficticia exclusiva de estos tests; nunca se persiste.
    const val PASSWORD = "Solo-pruebas-2026!"
  }
}
