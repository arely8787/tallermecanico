package mx.taller.api.security

import mx.taller.api.domain.Role
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.util.ReflectionTestUtils
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Reloj controlado, sin sleeps ni conexiones; prueba límites exactos y carreras de revocación. */
class TokenServiceTest {
  private class TestClock : Clock() {
    var now: Instant = Instant.parse("2026-01-01T00:00:00Z")
    override fun instant() = now
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
    fun advance(duration: Duration) { now = now.plus(duration) }
  }
  private val clock = TestClock()
  private val service = TokenService(clock)
  private val credential = "hash-bcrypt-ficticio"
  private fun create() = service.create(1, Role.ADMIN, credential)
  private fun stored() = ReflectionTestUtils.getField(service, "sessions") as Map<*, *>

  @Test fun almacenaSoloSha256DelToken() {
    val token = create()
    val expected = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
    assertThat(stored().keys.toList()).containsExactly(expected)
    assertThat(stored().toString()).doesNotContain(token, credential)
    assertThat(service.lookup(expected)).isNull()
    assertThat(service.isCurrent(token, credential)).isTrue()
  }

  @Test fun expiraExactamenteTrasTreintaMinutosInactiva() {
    val token = create()
    clock.advance(Duration.ofMinutes(30))
    assertThat(service.isCurrent(token, credential)).isFalse()
    assertThat(service.lookup(token)).isNull()
    assertThat(stored()).isEmpty()
  }

  @Test fun actividadValidaRenuevaInactividad() {
    val token = create()
    clock.advance(Duration.ofMinutes(29))
    assertThat(service.isCurrent(token, credential)).isTrue()
    clock.advance(Duration.ofMinutes(29))
    assertThat(service.lookup(token)).isNotNull()
    clock.advance(Duration.ofMinutes(1))
    assertThat(service.isCurrent(token, credential)).isFalse()
  }

  @Test fun lookupSoloNoRenuevaActividad() {
    val token = create()
    clock.advance(Duration.ofMinutes(29))
    assertThat(service.lookup(token)).isNotNull()
    clock.advance(Duration.ofMinutes(1))
    assertThat(service.lookup(token)).isNull()
  }

  @Test fun actividadNoSuperaOchoHorasAbsolutas() {
    val token = create()
    repeat(47) {
      clock.advance(Duration.ofMinutes(10))
      assertThat(service.isCurrent(token, credential)).isTrue()
    }
    clock.advance(Duration.ofMinutes(10))
    assertThat(service.isCurrent(token, credential)).isFalse()
    assertThat(service.lookup(token)).isNull()
  }

  @Test fun limpiezaEliminaSoloVencidas() {
    create()
    clock.advance(Duration.ofMinutes(20))
    val active = create()
    clock.advance(Duration.ofMinutes(10))
    service.removeExpired()
    assertThat(stored()).hasSize(1)
    assertThat(service.lookup(active)).isNotNull()
  }

  @Test fun revocacionEsIdempotenteYAislaOtrasSesiones() {
    val revoked = create()
    val active = create()
    service.revoke(revoked)
    service.revoke(revoked)
    assertThat(service.lookup(revoked)).isNull()
    assertThat(service.isCurrent(revoked, credential)).isFalse()
    assertThat(service.isCurrent(active, credential)).isTrue()
  }

  @Test fun cambioDeCredencialNoPermiteRecuperarSesionAnterior() {
    val token = create()
    assertThat(service.isCurrent(token, "otro-hash-ficticio")).isFalse()
    assertThat(service.isCurrent(token, credential)).isFalse()
    assertThat(stored()).isEmpty()
  }

  @Test fun peticionQueConsultoAntesDeLogoutNoPuedeReactivarSesion() {
    val token = create()
    val lookedUp = CountDownLatch(1)
    val revoked = CountDownLatch(1)
    val pool = Executors.newSingleThreadExecutor()
    try {
      val future = pool.submit<Boolean> {
        check(service.lookup(token) != null)
        lookedUp.countDown()
        check(revoked.await(5, TimeUnit.SECONDS))
        service.isCurrent(token, credential)
      }
      check(lookedUp.await(5, TimeUnit.SECONDS))
      service.revoke(token)
      revoked.countDown()
      assertThat(future.get(5, TimeUnit.SECONDS)).isFalse()
      assertThat(stored()).isEmpty()
    } finally { revoked.countDown(); pool.shutdownNow() }
  }

  @Test fun renovacionesConcurrentesYLimpiezaNoReactivanLogout() {
    val token = create()
    val start = CountDownLatch(1)
    val pool = Executors.newFixedThreadPool(4)
    try {
      val tasks = (1..3).map { pool.submit {
        check(start.await(5, TimeUnit.SECONDS))
        repeat(100) { service.isCurrent(token, credential); service.removeExpired() }
      } }
      val logout = pool.submit { start.countDown(); service.revoke(token) }
      logout.get(10, TimeUnit.SECONDS)
      tasks.forEach { it.get(10, TimeUnit.SECONDS) }
      assertThat(service.lookup(token)).isNull()
      assertThat(stored()).isEmpty()
    } finally { start.countDown(); pool.shutdownNow() }
  }
}
