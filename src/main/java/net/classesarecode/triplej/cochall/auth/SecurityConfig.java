package net.classesarecode.triplej.cochall.auth;

import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ContentSecurityPolicyHeaderWriter;
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationFilter;
import org.springframework.security.web.webauthn.management.JdbcPublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.JdbcUserCredentialRepository;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.UserCredentialRepository;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

@Configuration
@EnableScheduling
public class SecurityConfig {

    static final String STRICT_CSP = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; "
            + "base-uri 'self'; form-action 'self'; frame-ancestors 'none'";
    static final String TERMINAL_CSP = "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; "
            + "base-uri 'self'; form-action 'none'; frame-ancestors 'self'";
    /** The strict policy, except that the app itself (same origin) may show an administration page beside its sidebar. */
    static final String ADMIN_CSP = STRICT_CSP.replace("frame-ancestors 'none'", "frame-ancestors 'self'");
    static final org.springframework.security.web.util.matcher.RequestMatcher TERMINAL_PAGE =
            PathPatternRequestMatcher.withDefaults().matcher("/terminal.html");
    static final org.springframework.security.web.util.matcher.RequestMatcher ADMIN_PAGE =
            PathPatternRequestMatcher.withDefaults().matcher("/admin/**");

    /** Where Spring Security's WebAuthn support keeps the accounts that have passkeys, and the passkeys. */
    @Bean
    PublicKeyCredentialUserEntityRepository passkeyUsers(JdbcTemplate jdbc) { return new JdbcPublicKeyCredentialUserEntityRepository(jdbc); }

    @Bean
    UserCredentialRepository passkeys(JdbcTemplate jdbc) { return new JdbcUserCredentialRepository(jdbc); }

    /**
     * The exact origins a passkey may be used from: the configured ones, else the exact (wildcard-free) entries of the allowed-origins
     * setting, which behind a proxy is already the site's real address, else the public URL's.
     */
    static Set<String> passkeyOrigins(String[] configured, String[] allowedOrigins, String publicUrl) {
        Set<String> out = origins(configured, false);
        if (out.isEmpty()) out = origins(allowedOrigins, true);
        if (out.isEmpty()) {
            URI u = URI.create(publicUrl.strip());
            out.add(u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : ""));
        }
        return out;
    }

    private static Set<String> origins(String[] in, boolean exactOnly) {
        Set<String> out = new LinkedHashSet<>();
        if (in != null) Arrays.stream(in).map(String::strip).filter(o -> !o.isEmpty()).filter(o -> !exactOnly || !o.contains("*"))
                .map(o -> o.endsWith("/") ? o.substring(0, o.length() - 1) : o).forEach(out::add);
        return out;
    }

    /** The relying-party id: the configured one, else the host of the first origin a passkey may be used from. */
    static String relyingPartyId(String configured, Set<String> origins) {
        return configured == null || configured.isBlank() ? URI.create(origins.iterator().next()).getHost() : configured.strip();
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, AppUserRepository users, LoginEvents events, LoginThrottle throttle,
                                    PasskeyLoginEvents passkeyEvents, AuditService audit,
                                    @Value("${shellogue.passkeys.rp-id:}") String rpId,
                                    @Value("${shellogue.passkeys.origins:}") String[] passkeyOrigins,
                                    @Value("${shellogue.allowed-origins:}") String[] allowedOrigins,
                                    @Value("${shellogue.public-url:http://localhost:8080}") String publicUrl) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health/**", "/error", "/login", "/forgot", "/login/link", "/password/reset", "/demo/activate", "/api/version", "/css/pages.css", "/css/theme.css", "/js/theme-init.js", "/js/passkeys.js", "/webauthn/authenticate/options", "/login/webauthn", "/fonts/archivo-latin.woff2", "/fonts/jetbrains-mono-latin.woff2", "/favicon.ico", "/favicon.svg", "/apple-touch-icon.png", "/icon-192.png", "/icon-512.png", "/logo.svg", "/site.webmanifest").permitAll()
                        .requestMatchers("/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .formLogin(form -> form
                        .loginPage("/login")
                        .loginProcessingUrl("/login")
                        .usernameParameter("username")
                        .passwordParameter("password")
                        .successHandler(events)
                        .failureHandler(events))
                .webAuthn(w -> w
                        .rpName("Cochall")
                        .rpId(relyingPartyId(rpId, passkeyOrigins(passkeyOrigins, allowedOrigins, publicUrl)))
                        .allowedOrigins(passkeyOrigins(passkeyOrigins, allowedOrigins, publicUrl))
                        .disableDefaultRegistrationPage(true)
                        .withObjectPostProcessor(new ObjectPostProcessor<WebAuthnAuthenticationFilter>() {
                            @Override
                            public <O extends WebAuthnAuthenticationFilter> O postProcess(O filter) {
                                filter.setAuthenticationSuccessHandler(passkeyEvents);
                                filter.setAuthenticationFailureHandler(passkeyEvents);
                                return filter;
                            }
                        }))
                .logout(out -> out.logoutUrl("/logout").logoutSuccessUrl("/login?out").addLogoutHandler(events))
                .httpBasic(AbstractHttpConfigurer::disable)
                .headers(h -> h
                        // Two policies by path, never both on one response (browsers would apply both). Every page is strict. The
                        // terminal page, which holds nothing but xterm.js, also lets it add the <style> elements it builds itself.
                        // Scripts stay 'self' only, and the page is framed by the app (same origin) so the app's own policy stays strict.
                        .addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(TERMINAL_PAGE, new ContentSecurityPolicyHeaderWriter(TERMINAL_CSP)))
                        .addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(ADMIN_PAGE, new ContentSecurityPolicyHeaderWriter(ADMIN_CSP)))
                        .addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(new NegatedRequestMatcher(new org.springframework.security.web.util.matcher.OrRequestMatcher(TERMINAL_PAGE, ADMIN_PAGE)), new ContentSecurityPolicyHeaderWriter(STRICT_CSP)))
                        .frameOptions(f -> f.sameOrigin())
                        // same-origin, not no-referrer: nothing is sent to other sites, but a form post to this site still carries its Origin,
                        // which is how a mailed link learns the public address (no-referrer makes browsers send "Origin: null").
                        .referrerPolicy(r -> r.policy(org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy.SAME_ORIGIN)))
                .addFilterBefore(new LoginThrottleFilter(throttle), org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new ForcePasswordChangeFilter(users), AnonymousAuthenticationFilter.class)
                .addFilterAfter(new PasskeyAuditFilter(audit, users), AnonymousAuthenticationFilter.class);
        return http.build();
    }
}
