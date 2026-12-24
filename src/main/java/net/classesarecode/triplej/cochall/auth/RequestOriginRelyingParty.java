package net.classesarecode.triplej.cochall.auth;

import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.security.web.webauthn.api.AuthenticatorSelectionCriteria;
import org.springframework.security.web.webauthn.api.CredentialRecord;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialCreationOptions;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRequestOptions;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRpEntity;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.api.ResidentKeyRequirement;
import org.springframework.security.web.webauthn.api.UserVerificationRequirement;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialCreationOptionsRequest;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialRequestOptionsRequest;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.RelyingPartyAuthenticationRequest;
import org.springframework.security.web.webauthn.management.RelyingPartyRegistrationRequest;
import org.springframework.security.web.webauthn.management.UserCredentialRepository;
import org.springframework.security.web.webauthn.management.WebAuthnRelyingPartyOperations;
import org.springframework.security.web.webauthn.management.Webauthn4JRelyingPartyOperations;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.cors.CorsConfiguration;

/**
 * A passkey belongs to one site address, and the browser refuses to use an id that is not the page's own domain. Behind the
 * Ignition proxy the app cannot read its public address from the request (the proxy does not forward the host), so a fixed
 * default of "localhost" breaks every passkey there. Instead the site is the origin the browser says it is on, when that
 * origin is one the administrator already listed in {@code COCHALL_ALLOWED_ORIGINS}, the same rule that lets a mailed link
 * name the right host. Settings still win: with {@code COCHALL_PASSKEYS_ORIGINS} set, that is the only site.
 */
class RequestOriginRelyingParty implements WebAuthnRelyingPartyOperations {

    private final String configuredRpId;
    private final String rpName;
    private final PublicKeyCredentialUserEntityRepository userEntities;
    private final UserCredentialRepository credentials;
    private final Set<String> configuredOrigins;
    private final String fallbackOrigin;
    private final CorsConfiguration allowed = new CorsConfiguration();
    private final Map<String, WebAuthnRelyingPartyOperations> perOrigin = new ConcurrentHashMap<>();

    RequestOriginRelyingParty(String rpName, String configuredRpId, String[] configuredOrigins, String[] allowedOrigins, String publicUrl,
                              PublicKeyCredentialUserEntityRepository userEntities, UserCredentialRepository credentials) {
        this.rpName = rpName;
        this.configuredRpId = configuredRpId == null ? "" : configuredRpId.strip();
        this.userEntities = userEntities;
        this.credentials = credentials;
        this.configuredOrigins = origins(configuredOrigins);
        this.fallbackOrigin = originOf(publicUrl);
        var patterns = Arrays.stream(allowedOrigins == null ? new String[0] : allowedOrigins).map(String::strip).filter(s -> !s.isEmpty()).toList();
        if (!patterns.isEmpty()) allowed.setAllowedOriginPatterns(patterns);
    }

    /** The site a request is for: the configured one, else the browser's own origin when it is allowed, else the public URL. */
    String originFor(String requestOrigin) {
        if (!configuredOrigins.isEmpty()) return configuredOrigins.iterator().next();
        if (requestOrigin != null && !requestOrigin.isBlank() && allowed.getAllowedOriginPatterns() != null) {
            String o = requestOrigin.strip();
            if (allowed.checkOrigin(o) != null) return originOf(o);
        }
        return fallbackOrigin;
    }

    String rpIdFor(String origin) {
        return configuredRpId.isEmpty() ? URI.create(origin).getHost() : configuredRpId;
    }

    private WebAuthnRelyingPartyOperations current() {
        String browser = null;
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes s) browser = s.getRequest().getHeader("Origin");
        String origin = originFor(browser);
        return perOrigin.computeIfAbsent(origin, o -> {
            var rp = PublicKeyCredentialRpEntity.builder().name(rpName).id(rpIdFor(o)).build();
            Set<String> accepted = configuredOrigins.isEmpty() ? Set.of(o) : configuredOrigins;
            var operations = new Webauthn4JRelyingPartyOperations(userEntities, credentials, rp, accepted);
            // The library only prefers verification; "required" makes it refuse a response where the device did not check the person.
            operations.setCustomizeRequestOptions(options -> options.userVerification(UserVerificationRequirement.REQUIRED));
            operations.setCustomizeCreationOptions(options -> options.authenticatorSelection(AuthenticatorSelectionCriteria.builder()
                    .residentKey(ResidentKeyRequirement.REQUIRED).userVerification(UserVerificationRequirement.REQUIRED).build()));
            return operations;
        });
    }

    private static Set<String> origins(String[] in) {
        Set<String> out = new LinkedHashSet<>();
        if (in != null) Arrays.stream(in).map(String::strip).filter(o -> !o.isEmpty()).map(RequestOriginRelyingParty::originOf).forEach(out::add);
        return out;
    }

    static String originOf(String url) {
        URI u = URI.create(url.strip());
        return u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
    }

    @Override public PublicKeyCredentialCreationOptions createPublicKeyCredentialCreationOptions(PublicKeyCredentialCreationOptionsRequest r) { return current().createPublicKeyCredentialCreationOptions(r); }
    @Override public CredentialRecord registerCredential(RelyingPartyRegistrationRequest r) { return current().registerCredential(r); }
    @Override public PublicKeyCredentialRequestOptions createCredentialRequestOptions(PublicKeyCredentialRequestOptionsRequest r) { return current().createCredentialRequestOptions(r); }
    @Override public PublicKeyCredentialUserEntity authenticate(RelyingPartyAuthenticationRequest r) { return current().authenticate(r); }
}
