package net.classesarecode.triplej.cochall.ssh;

import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletRequest;
import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;
import net.classesarecode.triplej.cochall.auth.AuditService;
import net.classesarecode.triplej.cochall.auth.ClientIp;

/** Serves a host's setup script to a {@link SetupScriptLinks link}, without a sign-in. */
@Controller
class SetupScriptController {

    private final SetupScriptLinks links;
    private final HostService hosts;
    private final SshConnector connector;
    private final AppUserRepository users;
    private final AuditService audit;

    SetupScriptController(SetupScriptLinks links, HostService hosts, SshConnector connector, AppUserRepository users, AuditService audit) {
        this.links = links;
        this.hosts = hosts;
        this.connector = connector;
        this.users = users;
        this.audit = audit;
    }

    @GetMapping(value = "/setup/{token}", produces = MediaType.TEXT_PLAIN_VALUE)
    ResponseEntity<byte[]> script(@PathVariable String token, HttpServletRequest req) throws java.io.IOException {
        var link = links.find(token).orElseThrow(SetupScriptController::gone);
        // Checked again now: the administrator or the host may have changed since the link was made.
        AppUser admin = users.findById(link.adminId()).filter(u -> u.admin() && u.enabled()).orElseThrow(SetupScriptController::gone);
        Host h = hosts.find(link.hostId()).filter(x -> x.managementAccount() != null).orElseThrow(SetupScriptController::gone);
        audit.record(admin.username(), "host.setup-script.download", h.name(), "management account " + h.managementAccount() + ", by link", ClientIp.of(req));
        String script = ManagementSetupScript.render(h.name(), h.managementAccount(), connector.adminPublicKey(admin.id()), admin.username(), connector.wakePublicKey(), h.powerOff());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + ManagementSetupScript.fileName(h.name()) + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(script.getBytes(StandardCharsets.UTF_8));
    }

    private static ResponseStatusException gone() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
}
