package mx.taller.api.auth

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.task.TaskExecutor
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Service
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Canal de entrega sustituible por un mock, sin transmitir el token mediante la API. */
interface RecoveryMail {
  fun send(recipient: String, token: String)
}

@Configuration
class RecoveryMailConfiguration {
  /** La cola limitada evita acumular indefinidamente mensajes durante una caída de SMTP. */
  @Bean("recoveryMailExecutor")
  fun executor() = ThreadPoolTaskExecutor().apply {
    corePoolSize = 1
    maxPoolSize = 2
    setQueueCapacity(100)
    setThreadNamePrefix("recovery-mail-")
  }
}

/** Envía fuera del hilo HTTP y nunca registra destinatarios, enlaces ni excepciones SMTP. */
@Service
class SmtpRecoveryMail(
  private val sender: JavaMailSender,
  @Qualifier("recoveryMailExecutor") private val executor: TaskExecutor,
  @Value("\${recovery.mail-enabled:false}") private val enabled: Boolean,
  @Value("\${recovery.base-url:}") private val baseUrl: String,
  @Value("\${recovery.from:}") private val from: String
) : RecoveryMail {
  private val logger = LoggerFactory.getLogger(SmtpRecoveryMail::class.java)

  init {
    if (enabled) {
      val base = try { URI(baseUrl) } catch (_: Exception) { null }
      require(base != null && base.host != null && base.userInfo == null &&
        base.rawQuery == null && base.rawFragment == null &&
        (base.scheme == "https" || (base.scheme == "http" && base.host in setOf("localhost", "127.0.0.1")))) {
        "RECOVERY_BASE_URL debe ser una URL HTTPS confiable sin credenciales, query ni fragmento; HTTP solo en loopback"
      }
      require(from.isNotBlank() && !from.contains('\r') && !from.contains('\n')) {
        "SMTP_FROM es obligatorio y no puede contener saltos de línea"
      }
    }
  }

  /** Un fallo de entrega o de capacidad no cambia el contrato público de recuperación. */
  override fun send(recipient: String, token: String) {
    if (!enabled) return
    try {
      executor.execute {
        try {
          val link = "$baseUrl#resetToken=${URLEncoder.encode(token, StandardCharsets.UTF_8)}"
          val message = SimpleMailMessage().apply {
            setFrom(this@SmtpRecoveryMail.from)
            setTo(recipient)
            subject = "Recupera tu acceso a Taller Morado"
            text = "Abre este enlace para cambiar tu contraseña:\n$link\n\n" +
              "El enlace caduca en 30 minutos y solo puede utilizarse una vez. " +
              "Si no solicitaste este cambio, ignora este correo."
          }
          sender.send(message)
        } catch (_: Exception) {
          logger.warn("No se pudo entregar un correo de recuperación")
        }
      }
    } catch (_: RuntimeException) {
      logger.warn("No se pudo encolar un correo de recuperación")
    }
  }
}
