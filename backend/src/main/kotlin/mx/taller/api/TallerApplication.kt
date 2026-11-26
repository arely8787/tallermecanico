package mx.taller.api

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication(exclude = [org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration::class])
class TallerApplication
fun main(args: Array<String>) {
  runApplication<TallerApplication>(*args)
}
