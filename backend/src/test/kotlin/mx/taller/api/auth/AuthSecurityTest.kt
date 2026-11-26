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
@WebMvcTest(controllers = [AuthController::class], excludeAutoConfiguration = [
  org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration::class
])
@ContextConfiguration(classes = [
  AuthController::class, UserFacade::class, SecurityConfig::class,
  TokenFilter::class, TokenService::class, PasswordRecoveryService::class
])
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ExtendWith(OutputCaptureExtension::class)
class AuthSecurityTest {
  @Autowired private lateinit var mvc: MockMvc
  @Autowired private lateinit var mapper: ObjectMapper
  @Autowired private lateinit var encoder: PasswordEncoder
  @Autowired private lateinit var tokens: TokenService
  @MockitoBean private lateinit var recoveryMail: RecoveryMail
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
    `when`(users.lockByEmail(user.email)).thenReturn(user)
    val existing = forgot(user.email)
    val absent = forgot("ausente@example.test")

    assertThat(existing.status).isEqualTo(absent.status)
    assertThat(existing.contentType).isEqualTo(absent.contentType)
    assertThat(existing.contentAsString).isEqualTo(absent.contentAsString)
    assertThat(mapper.readTree(existing.contentAsString).fieldNames().asSequence().toList())
      .containsExactly("message")
    val internalToken = requireNotNull(user.resetToken)
    val sent = org.mockito.Mockito.mockingDetails(recoveryMail).invocations.single().arguments[1] as String
    verify(recoveryMail).send(user.email, sent)
    assertThat(internalToken).isEqualTo(PasswordRecoveryService.digest(sent)).hasSize(64)
    assertThat(sent).isNotEqualTo(internalToken)
    verifyNoMoreInteractions(recoveryMail)
    assertThat(existing.contentAsString).doesNotContain(internalToken, sent)
    assertThat(absent.contentAsString).doesNotContain(internalToken, sent)
    assertThat(output.all).doesNotContain(internalToken, sent, PASSWORD, user.passwordHash)
  }

  @Test
  fun recuperacionConservaCaducidadDeTreintaMinutosYReemplazaToken() {
    val user = user(Role.CLIENTE)
    user.resetToken = "token-anterior-ficticio"
    `when`(users.lockByEmail(user.email)).thenReturn(user)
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
    verify(users).lockByEmail("ausente@example.test")
    verifyNoMoreInteractions(users)
    verifyNoInteractions(recoveryMail)
  }

  @Test
  fun recuperacionAplicaEsperaMinimaEnAmbasRutas() {
    val user = user(Role.CLIENTE)
    `when`(users.lockByEmail(user.email)).thenReturn(user)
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
    user.resetToken = PasswordRecoveryService.digest("token-vencido-ficticio")
    user.resetExpiresAt = Instant.now().minusSeconds(1)
    `when`(users.findByResetToken(user.resetToken!!)).thenReturn(user)
    mvc.perform(post("/api/auth/reset-password")
      .contentType(MediaType.APPLICATION_JSON)
      .content(mapper.writeValueAsString(mapOf("token" to "token-vencido-ficticio", "password" to PASSWORD))))
      .andExpect(status().isBadRequest)
      .andExpect(jsonPath("$.developmentToken").doesNotExist())
      .andExpect(jsonPath("$.token").doesNotExist())
    verify(users, never()).save(user)
  }

  @Test
  fun enlaceEnviadoPermiteCambiarContrasenaUnaSolaVez() {
    val user = user(Role.CLIENTE)
    `when`(users.lockByEmail(user.email)).thenReturn(user)
    forgot(user.email)
    val sent = org.mockito.Mockito.mockingDetails(recoveryMail).invocations.single().arguments[1] as String
    verify(recoveryMail).send(user.email, sent)
    val token = sent
    `when`(users.findByResetToken(PasswordRecoveryService.digest(token))).thenAnswer { if (user.resetToken == PasswordRecoveryService.digest(token)) user else null }
    val request = mapper.writeValueAsString(mapOf("token" to token, "password" to "Nueva-clave-ficticia!"))
    mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON).content(request))
      .andExpect(status().isOk)
      .andExpect(jsonPath("$.token").doesNotExist())
    assertThat(encoder.matches("Nueva-clave-ficticia!", user.passwordHash)).isTrue()
    assertThat(user.resetToken).isNull()
    assertThat(user.resetExpiresAt).isNull()
    mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON).content(request))
      .andExpect(status().isBadRequest)
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = [false, true])
  fun cambiarORestablecerRevocaTodasLasSesiones(change: Boolean) {
    val user = user(Role.ADMIN)
    `when`(users.findById(user.id!!)).thenReturn(Optional.of(user))
    `when`(users.findByEmail(user.email)).thenReturn(user)
    `when`(users.lockById(user.id!!)).thenReturn(user)
    user.resetToken = PasswordRecoveryService.digest("pendiente-ficticio")
    user.resetExpiresAt = Instant.now().plusSeconds(1800)
    `when`(users.findByResetToken(user.resetToken!!)).thenReturn(user)
    val previous = (1..2).map { tokens.create(user.id!!, user.role, user.passwordHash) }
    previous.forEach { mvc.perform(get("/api/users").header("Authorization", "Bearer $it")).andExpect(status().isOk) }
    val path = if (change) "/api/account/password" else "/api/auth/reset-password"
    val body = if (change) mapOf("currentPassword" to PASSWORD, "password" to "Nueva-ficticia!")
      else mapOf("token" to "pendiente-ficticio", "password" to "Nueva-ficticia!")
    mvc.perform(post(path).header("Authorization", "Bearer ${previous.first()}")
      .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body))).andExpect(status().isOk)
    assertThat(user.resetToken).isNull()
    assertThat(user.resetExpiresAt).isNull()
    assertThat(user.passwordHash).startsWith("\$2a\$12\$")
    previous.forEach { mvc.perform(get("/api/users").header("Authorization", "Bearer $it")).andExpect(status().isUnauthorized) }
    checkLogin(user, PASSWORD, false)
    checkLogin(user, "Nueva-ficticia!", true)
  }

  @Test
  fun cambioExigeSesionYClaveActualCorrecta() {
    val user = user(Role.ADMIN)
    `when`(users.findById(user.id!!)).thenReturn(Optional.of(user))
    `when`(users.lockById(user.id!!)).thenReturn(user)
    val token = tokens.create(user.id!!, user.role, user.passwordHash)
    val request = mapper.writeValueAsString(mapOf("currentPassword" to "incorrecta", "password" to "Nueva-ficticia!"))
    mvc.perform(post("/api/account/password").contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isUnauthorized)
    mvc.perform(post("/api/account/password").header("Authorization", "Bearer $token")
      .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isBadRequest)
    assertThat(encoder.matches(PASSWORD, user.passwordHash)).isTrue()
    mvc.perform(get("/api/users").header("Authorization", "Bearer $token")).andExpect(status().isOk)
  }

  @Test
  fun logoutRevocaBearerYConservaOtrasSesiones() {
    val user = user(Role.ADMIN)
    `when`(users.findById(user.id!!)).thenReturn(Optional.of(user))
    val token = tokens.create(user.id!!, user.role, user.passwordHash)
    val other = tokens.create(user.id!!, user.role, user.passwordHash)
    mvc.perform(post("/api/auth/logout").header("Authorization", "Bearer $token"))
      .andExpect(status().isNoContent).andExpect(content().string(""))
    assertThat(tokens.lookup(token)).isNull()
    mvc.perform(get("/api/users").header("Authorization", "Bearer $token")).andExpect(status().isUnauthorized)
    mvc.perform(get("/api/users").header("Authorization", "Bearer $other")).andExpect(status().isOk)
    mvc.perform(post("/api/auth/logout").header("Authorization", "Bearer $token")).andExpect(status().isUnauthorized)
  }

  @Test
  fun logoutSinTokenOConTokenInvalidoRequiereAutenticacion() {
    mvc.perform(post("/api/auth/logout")).andExpect(status().isUnauthorized)
    mvc.perform(post("/api/auth/logout").header("Authorization", "Bearer invalido-ficticio"))
      .andExpect(status().isUnauthorized)
    verifyNoInteractions(users)
  }

  @Test
  fun rutasAuthNoDeclaradasYMetodosDistintosDePostRequierenBearer() {
    for (path in listOf("/api/auth/login", "/api/auth/forgot-password", "/api/auth/reset-password")) {
      mvc.perform(get(path)).andExpect(status().isUnauthorized)
      mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(path))
        .andExpect(status().isUnauthorized)
    }
    mvc.perform(post("/api/auth/futura-ruta")).andExpect(status().isUnauthorized)
  }

  @Test
  fun basicYFormularioNoAutenticanNiRedirigen() {
    mvc.perform(get("/api/users").header("Authorization", "Basic dXNlcjpmYWtl"))
      .andExpect(status().isUnauthorized)
      .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("WWW-Authenticate", "Bearer"))
    mvc.perform(get("/login")).andExpect(status().isUnauthorized)
    mvc.perform(post("/login").param("username", "user").param("password", "ficticia"))
      .andExpect(status().isUnauthorized)
    val filters = chain.getFilters("/api/users")
    assertThat(filters.none { it is org.springframework.security.web.authentication.www.BasicAuthenticationFilter }).isTrue()
    assertThat(filters.none { it is org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter }).isTrue()
  }

  @Autowired private lateinit var chain: org.springframework.security.web.FilterChainProxy
  @Autowired private lateinit var context: org.springframework.context.ApplicationContext

  @Test
  fun aplicacionExcluyeUsuarioPredeterminadoDeSpring() {
    val config = mx.taller.api.TallerApplication::class.java
      .getAnnotation(org.springframework.boot.autoconfigure.SpringBootApplication::class.java)
    assertThat(config.exclude.toList()).contains(
      org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration::class)
    assertThat(context.getBeansOfType(org.springframework.security.core.userdetails.UserDetailsService::class.java)).isEmpty()
  }

  private fun checkLogin(user: User, password: String, success: Boolean) {
    val result = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
      .content(mapper.writeValueAsString(mapOf("email" to user.email, "password" to password))))
    if (!success) { result.andExpect(status().isUnauthorized); return }
    val response = result.andExpect(status().isOk).andReturn().response
    val token = mapper.readTree(response.contentAsString)["token"].asText()
    mvc.perform(get("/api/users").header("Authorization", "Bearer $token")).andExpect(status().isOk)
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
    return "Bearer ${tokens.create(user.id!!, role, user.passwordHash)}"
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
