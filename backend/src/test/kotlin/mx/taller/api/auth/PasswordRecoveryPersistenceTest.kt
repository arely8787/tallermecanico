package mx.taller.api.auth

import mx.taller.api.domain.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Bean
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Base H2 efímera: ejecuta JPA y bloqueos reales, sin conectar con MySQL ni cargar SeedData. */
@DataJpaTest(properties = ["spring.jpa.hibernate.ddl-auto=create-drop", "spring.jpa.show-sql=false"], showSql = false)
@Import(PasswordRecoveryService::class, PasswordRecoveryPersistenceTest.Config::class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PasswordRecoveryPersistenceTest {
  @TestConfiguration class Config {
    @Bean fun encoder(): PasswordEncoder = BCryptPasswordEncoder(12)
  }
  @Autowired lateinit var users: UserRepository
  @Autowired lateinit var passwords: PasswordRecoveryService
  @Autowired lateinit var encoder: PasswordEncoder

  private fun user() = users.saveAndFlush(User(name="Prueba", email="${UUID.randomUUID()}@example.test",
    passwordHash=encoder.encode("Anterior-ficticia!")))

  @Test fun almacenaSoloHashYRevocaTokenAnterior() {
    val user = user()
    passwords.issue(user.email, "primero-ficticio")
    passwords.issue(user.email, "segundo-ficticio")
    val stored = users.findById(user.id!!).orElseThrow()
    assertThat(stored.resetToken).isEqualTo(PasswordRecoveryService.digest("segundo-ficticio")).hasSize(64)
    assertThat(stored.resetExpiresAt).isBetween(Instant.now().plusSeconds(1790), Instant.now().plusSeconds(1800))
    assertThat(passwords.reset("primero-ficticio", "Nueva-ficticia!")).isFalse()
    assertThat(passwords.reset("segundo-ficticio", "Nueva-ficticia!")).isTrue()
    assertThat(passwords.reset("segundo-ficticio", "Otra-ficticia!")).isFalse()
    val changed = users.findById(user.id!!).orElseThrow()
    assertThat(encoder.matches("Nueva-ficticia!", changed.passwordHash)).isTrue()
    assertThat(encoder.matches("Anterior-ficticia!", changed.passwordHash)).isFalse()
    assertThat(changed.passwordHash).startsWith("\$2a\$12\$")
    assertThat(changed.resetToken).isNull()
  }

  @Test fun rechazaTokenInvalidoExpiradoYHashComoCredencial() {
    val user = user()
    passwords.issue(user.email, "expirado-ficticio")
    val stored = users.findById(user.id!!).orElseThrow()
    assertThat(passwords.reset(stored.resetToken!!, "Nueva-ficticia!")).isFalse()
    stored.resetExpiresAt = Instant.now().minusSeconds(1)
    users.saveAndFlush(stored)
    assertThat(passwords.reset("expirado-ficticio", "Nueva-ficticia!")).isFalse()
    assertThat(passwords.reset("invalido-ficticio", "Nueva-ficticia!")).isFalse()
    assertThat(encoder.matches("Anterior-ficticia!", users.findById(user.id!!).orElseThrow().passwordHash)).isTrue()
  }

  @Test fun solicitudesConcurrentesSoloPermitenUnConsumo() {
    val user = user()
    passwords.issue(user.email, "concurrente-ficticio")
    val ready = CountDownLatch(4)
    val start = CountDownLatch(1)
    val pool = Executors.newFixedThreadPool(4)
    try {
      val tasks = (1..4).map { index -> pool.submit(Callable {
        ready.countDown()
        check(start.await(10, TimeUnit.SECONDS))
        index to passwords.reset("concurrente-ficticio", "Nueva-ficticia-$index!")
      }) }
      check(ready.await(10, TimeUnit.SECONDS))
      start.countDown()
      val results = tasks.map { it.get(20, TimeUnit.SECONDS) }
      assertThat(results.count { it.second }).isEqualTo(1)
      val winner = results.single { it.second }.first
      assertThat(encoder.matches("Nueva-ficticia-$winner!", users.findById(user.id!!).orElseThrow().passwordHash)).isTrue()
    } finally { start.countDown(); pool.shutdownNow() }
  }
}
