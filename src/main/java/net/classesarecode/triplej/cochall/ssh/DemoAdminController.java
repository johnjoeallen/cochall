package net.classesarecode.triplej.cochall.ssh;

import java.security.Principal;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import net.classesarecode.triplej.cochall.auth.AppUserRepository;

/** Administrator view of the sandbox VM connection: the control key to install, and who has a sandbox. */
@Controller
@ConditionalOnProperty(name = "shellogue.demo.enabled", havingValue = "true")
class DemoAdminController {

    private final DemoSandboxService demo;
    private final SshConnector connector;
    private final AppUserRepository users;
    private final String target;
    private final org.springframework.beans.factory.ObjectProvider<SharedMachineService> shared;

    DemoAdminController(DemoSandboxService demo, SshConnector connector, AppUserRepository users,
                        org.springframework.beans.factory.ObjectProvider<SharedMachineService> shared,
                        @org.springframework.beans.factory.annotation.Value("${shellogue.demo.control-user}") String user,
                        @org.springframework.beans.factory.annotation.Value("${shellogue.demo.sandbox-host}") String host,
                        @org.springframework.beans.factory.annotation.Value("${shellogue.demo.control-port}") int port) {
        this.target = user + "@" + host + ":" + port;
        this.shared = shared;
        this.demo = demo;
        this.connector = connector;
        this.users = users;
    }

    @GetMapping("/admin/demo")
    String page(Model m) {
        return render(m, null);
    }

    @PostMapping("/admin/demo/destroy")
    String destroy(Model m, Principal p, @RequestParam UUID user, @RequestParam String image) {
        String error = null;
        try {
            demo.destroy(users.findById(user).orElseThrow(), image);
        } catch (RuntimeException e) {
            error = e.getMessage();
        }
        return render(m, error);
    }

    /** After the VM has been rebuilt: makes every shared-machine account again, with the same uid, so each person's files are theirs again. */
    @PostMapping("/admin/demo/shared/restore")
    String restoreShared(Model m) {
        SharedMachineService machine = shared.getIfAvailable();
        if (machine == null) return render(m, "The shared demo machine is not switched on.");
        var failed = machine.restoreAll();
        return render(m, failed.isEmpty() ? null : "Some accounts could not be made: " + String.join("; ", failed));
    }

    private String render(Model m, String error) {
        SharedMachineService machine = shared.getIfAvailable();
        m.addAttribute("sharedMachine", machine != null);
        m.addAttribute("sharedAccounts", machine == null ? java.util.List.of() : machine.accounts());
        m.addAttribute("controlKey", connector.controlPublicKey());
        m.addAttribute("images", demo.images());
        m.addAttribute("sandboxes", demo.overview());
        m.addAttribute("waiting", demo.waiting());
        m.addAttribute("problem", demo.connectionProblem());
        m.addAttribute("target", target);
        m.addAttribute("error", error);
        return "demo";
    }
}
