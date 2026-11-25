package mx.taller.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatIllegalArgumentException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.*
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.core.task.TaskExecutor
import org.springframework.mail.MailSendException
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender

/** Transporte y ejecutor simulados: ninguna prueba abre conexiones SMTP. */
@ExtendWith(OutputCaptureExtension::class)
class SmtpRecoveryMailTest {
  private val sender = mock(JavaMailSender::class.java)

  @Test
  fun encolaYConstruyeEnlaceConBaseConfiable(output: CapturedOutput) {
    val tasks = mutableListOf<Runnable>()
    val mail = SmtpRecoveryMail(sender, TaskExecutor { tasks.add(it) }, true,
      "https://taller.example.test/", "avisos@example.test")
    mail.send("persona@example.test", "token-ficticio")
    verifyNoInteractions(sender)
    assertThat(tasks).hasSize(1)
    tasks.single().run()
    val captor = ArgumentCaptor.forClass(SimpleMailMessage::class.java)
    verify(sender).send(captor.capture())
    assertThat(captor.value.to).containsExactly("persona@example.test")
    assertThat(captor.value.from).isEqualTo("avisos@example.test")
    assertThat(captor.value.text).contains("https://taller.example.test/#resetToken=token-ficticio", "30 minutos")
    assertThat(output.all).doesNotContain("token-ficticio", "persona@example.test")
  }

  @Test
  fun falloSmtpNoPropagaNiRegistraDatosSensibles(output: CapturedOutput) {
    doThrow(MailSendException("token-ficticio clave-ficticia")).`when`(sender).send(any(SimpleMailMessage::class.java))
    val mail = SmtpRecoveryMail(sender, SyncTaskExecutor(), true,
      "https://taller.example.test/", "avisos@example.test")
    assertThatCode { mail.send("persona@example.test", "token-ficticio") }.doesNotThrowAnyException()
    assertThat(output.all).doesNotContain("token-ficticio", "clave-ficticia", "persona@example.test")
  }

  @Test
  fun colaLlenaNoPropagaNiRegistraDatosSensibles(output: CapturedOutput) {
    val mail = SmtpRecoveryMail(sender, TaskExecutor { throw java.util.concurrent.RejectedExecutionException("token-ficticio") },
      true, "https://taller.example.test/", "avisos@example.test")
    assertThatCode { mail.send("persona@example.test", "token-ficticio") }.doesNotThrowAnyException()
    verifyNoInteractions(sender)
    assertThat(output.all).doesNotContain("token-ficticio", "persona@example.test")
  }

  @Test
  fun deshabilitadoNoEnviaCorreo() {
    SmtpRecoveryMail(sender, SyncTaskExecutor(), false, "", "").send("persona@example.test", "token-ficticio")
    verifyNoInteractions(sender)
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "http://public.example.test/", "https://user:pass@example.test/", "https://example.test/?host=otro", "https://example.test/#otro", "javascript:alert(1)"])
  fun rechazaBasesNoConfiables(base: String) {
    assertThatIllegalArgumentException().isThrownBy {
      SmtpRecoveryMail(sender, SyncTaskExecutor(), true, base, "avisos@example.test")
    }
  }
}
