package com.example.mandujoa.api.auth

import com.example.mandujoa.application.auth.AuthService
import com.example.mandujoa.application.auth.SessionPrincipal
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.security.web.context.SecurityContextHolderFilter
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.security.web.csrf.CookieCsrfTokenRepository
import org.springframework.security.web.csrf.CsrfFilter
import org.springframework.security.web.csrf.CsrfToken
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Login and sessions (ADR 0009 §1).
 *
 * - Every path under `/api/` needs a session, except sign-in, Google's OAuth callback (it checks its own
 *   `state`) and the dev-only status API. Pages load without one; the app asks the API who is signed in.
 * - No session: 401 as JSON. A change without the CSRF token: 403.
 * - CSRF: the token is in the `XSRF-TOKEN` cookie, which the app reads and sends back as
 *   `X-XSRF-TOKEN`. No token or JWT is kept in the browser's storage.
 * - Sign-in, sign-out and password change are [AuthController]'s; the session stores only a
 *   [SessionPrincipal], and [SessionCheckFilter] turns it into the current user on every request.
 *
 * In the `api` layer, not `config`, because it wires the session check, which needs the auth service.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
class SecurityConfig(private val env: Environment) {

    /** Cookies are `Secure` everywhere but dev, which runs over plain HTTP. */
    private val secureCookies: Boolean get() = !env.acceptsProfiles(Profiles.of("dev"))

    @Bean
    fun securityContextRepository(): SecurityContextRepository = HttpSessionSecurityContextRepository()

    @Bean
    fun csrfTokenRepository(): CookieCsrfTokenRepository = CookieCsrfTokenRepository.withHttpOnlyFalse().apply {
        setCookieCustomizer { it.sameSite("Lax").secure(secureCookies) }
    }

    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        auth: AuthService,
        contexts: SecurityContextRepository,
        csrfTokens: CookieCsrfTokenRepository,
    ): SecurityFilterChain {
        http
            .securityContext { it.securityContextRepository(contexts) }
            .csrf {
                // The plain handler: the header must equal the cookie, as a single-page app sends it.
                it.csrfTokenRepository(csrfTokens).csrfTokenRequestHandler(CsrfTokenRequestAttributeHandler())
            }
            .authorizeHttpRequests {
                it.requestMatchers(HttpMethod.POST, LOGIN).permitAll()
                    .requestMatchers(HttpMethod.GET, OAUTH_CALLBACK).permitAll()
                    .requestMatchers(STATUS_API).permitAll()
                    .requestMatchers("/api/**").authenticated()
                    .anyRequest().permitAll()
            }
            .exceptionHandling {
                it.authenticationEntryPoint { _, response, _ -> json(response, 401, "Sign in to continue") }
                it.accessDeniedHandler { _, response, _ -> json(response, 403, "The request was refused: reload the page and try again") }
            }
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            .logout { it.disable() }
            .requestCache { it.disable() }
            .addFilterAfter(SessionCheckFilter(auth), SecurityContextHolderFilter::class.java)
            .addFilterAfter(CsrfCookieFilter(), CsrfFilter::class.java)
        return http.build()
    }

    companion object {
        const val LOGIN = "/api/auth/login"
        const val OAUTH_CALLBACK = "/api/oauth/google/callback"
        /** Dev only, removed before public release (CLAUDE.md). */
        const val STATUS_API = "/api/status/**"

        fun json(response: HttpServletResponse, status: Int, message: String) {
            response.status = status
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.characterEncoding = "UTF-8"
            response.writer.write("""{"message":"$message"}""")
        }
    }
}

/**
 * Turns the session's [SessionPrincipal] into the current user for this request, fresh from the
 * database ([AuthService.check]). A session whose user is gone or disabled, changed the password
 * since, or signed in over 7 days ago is ended here, so the request goes on signed out (401).
 *
 * The replaced context is not saved: the session keeps only the principal.
 */
class SessionCheckFilter(private val auth: AuthService) : OncePerRequestFilter() {
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val principal = SecurityContextHolder.getContext().authentication?.principal as? SessionPrincipal
        if (principal != null) {
            val actor = auth.check(principal)
            if (actor == null) {
                SecurityContextHolder.clearContext()
                request.getSession(false)?.invalidate()
            } else {
                val token = UsernamePasswordAuthenticationToken.authenticated(
                    actor, null, listOf(SimpleGrantedAuthority("ROLE_${actor.role.name}")),
                )
                token.details = principal
                SecurityContextHolder.setContext(SecurityContextImpl(token))
            }
        }
        chain.doFilter(request, response)
    }
}

/** Writes the `XSRF-TOKEN` cookie on every response, so the app has a token before its first change. */
class CsrfCookieFilter : OncePerRequestFilter() {
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        (request.getAttribute(CsrfToken::class.java.name) as? CsrfToken)?.token
        chain.doFilter(request, response)
    }
}
