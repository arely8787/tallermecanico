package mx.taller.api.security

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.stereotype.Component
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.filter.OncePerRequestFilter
import mx.taller.api.domain.UserRepository
import mx.taller.api.domain.UserStatus

@Configuration @EnableWebSecurity @EnableMethodSecurity
@org.springframework.scheduling.annotation.EnableScheduling
class SecurityConfig(private val tokenFilter: TokenFilter) {
  @Bean fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder(12)
  /** Distingue la falta de autenticación (401) de los permisos insuficientes (403). */
  @Bean fun filterChain(http: HttpSecurity): SecurityFilterChain = http
    .csrf { it.disable() }.cors { }
    .httpBasic { it.disable() }
    .formLogin { it.disable() }
    .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
    .exceptionHandling { exceptions ->
      exceptions.authenticationEntryPoint { _, response, _ ->
        response.status = HttpServletResponse.SC_UNAUTHORIZED
        response.setHeader("WWW-Authenticate", "Bearer")
        response.contentType = "application/json"
        response.characterEncoding = "UTF-8"
        response.writer.write("""{"message":"Se requiere un token de autenticación válido"}""")
      }
    }
    .authorizeHttpRequests {
      it.requestMatchers(org.springframework.http.HttpMethod.POST,
        "/api/auth/login", "/api/auth/forgot-password", "/api/auth/reset-password")
        .permitAll().anyRequest().authenticated()
    }
    .addFilterBefore(tokenFilter, UsernamePasswordAuthenticationFilter::class.java)
    .build()
}

@Component
class TokenFilter(private val tokens: TokenService, private val users: UserRepository): OncePerRequestFilter() {
 override fun doFilterInternal(req: HttpServletRequest, res: HttpServletResponse, chain: FilterChain) {
   val token=req.getHeader("Authorization")?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")
   token?.let { tokens.lookup(it) }?.let { (id, _) ->
     val user = users.findById(id).orElse(null)
     if (user?.status != UserStatus.ACTIVE || !tokens.isCurrent(token!!, user.passwordHash)) return@let
     val auth=UsernamePasswordAuthenticationToken(id, null, listOf(SimpleGrantedAuthority("ROLE_${user.role}")))
     org.springframework.security.core.context.SecurityContextHolder.getContext().authentication=auth
   }
   chain.doFilter(req,res)
 }
}
