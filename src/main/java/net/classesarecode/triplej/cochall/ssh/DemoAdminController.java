package net.classesarecode.triplej.cochall.ssh;

import java.security.Principal;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import net.classesarecode.triplej.cochall.auth.AuditService;

/** Administrator view of the shared demo machines: add and remove them, the control key to install on each, whether each answers, and who has an account. */
@Controller
@ConditionalOnProperty(name = "shellogue.demo.enabled", havingValue = "true")
class DemoAdminController {

    private final SharedMachineService shared;
    private final DemoMachines machines;
    private final SshConnector connector;
    private final AuditService audit;
    private final String controlUser;

    DemoAdminController(SharedMachineService shared, DemoMachines machines, SshConnector connector, AuditService audit,
                        @org.springframework.beans.factory.annotation.Value("${shellogue.demo.shared.control-user}") String controlUser) {
        this.shared = shared;
        this.machines = machines;
        this.connector = connector;
        this.audit = audit;
        this.controlUser = controlUser;
    }

    @GetMapping("/admin/demo")
    String page(Model m) {
        return render(m, null);
    }

    /** Step 1 of adding a machine: fetch the key it presents so the administrator can check its fingerprint. */
    @PostMapping("/admin/demo/machines/scan")
    String scan(Model m, Principal p, @RequestParam String key, @RequestParam String label, @RequestParam String host, @RequestParam(defaultValue = "22") int port) {
        try {
            String k = key.strip().toLowerCase();
            // Checked with a placeholder key first, so a bad name or address is refused before anything connects.
            DemoMachines.checkAddress(k, label.strip(), host.strip(), port);
            var s = connector.scan(host.strip(), port, controlUser);
            audit.record(p.getName(), "demo.machine.scan", k, host.strip() + ":" + port);
            m.addAttribute("pending", Map.of("key", k, "label", label.strip(), "host", host.strip(), "port", port, "hostKey", s.key(), "fingerprint", s.fingerprint(),
                    "known", machines.find(k).map(DemoMachine::hostKey).orElse("")));
            return render(m, null);
        } catch (IllegalArgumentException | SshFailure e) {
            return render(m, e.getMessage());
        }
    }

    /** Step 2: the administrator confirms the fingerprint, which pins the key. A key that is already there is changed. */
    @PostMapping("/admin/demo/machines")
    String add(Model m, Principal p, @RequestParam String key, @RequestParam String label, @RequestParam String host, @RequestParam int port,
               @RequestParam String hostKey, @RequestParam String fingerprint) {
        try {
            DemoMachine machine = new DemoMachine(key, label.strip(), host.strip(), port, hostKey.strip());
            DemoMachines.check(machine);
            if (!SshConnector.fingerprintOf(machine.hostKey()).equals(fingerprint)) throw new IllegalArgumentException("That key is not the one that was shown. Fetch it again.");
            boolean added = machines.save(machine);
            audit.record(p.getName(), added ? "demo.machine.add" : "demo.machine.change", key, host.strip() + ":" + port + " key " + fingerprint);
            return "redirect:/admin/demo";
        } catch (IllegalArgumentException e) {
            return render(m, e.getMessage());
        }
    }

    @PostMapping("/admin/demo/machines/{key}/remove")
    String remove(Model m, Principal p, @PathVariable String key) {
        if (shared.removeMachine(key)) audit.record(p.getName(), "demo.machine.remove", key, "");
        return "redirect:/admin/demo";
    }

    /** After a VM has been rebuilt: makes every account again on every machine, with the same uid, so each person's files are theirs again. */
    @PostMapping("/admin/demo/shared/restore")
    String restoreShared(Model m) {
        var failed = shared.restoreAll();
        return render(m, failed.isEmpty() ? null : "Some accounts could not be made: " + String.join("; ", failed));
    }

    /**
     * The command, run on the machine that hosts the VM, that installs the control key on this one. Always in full, with the directory
     * and port: the first VM (port 2200) lives in the default directory, any other in its own cochall-demo-vm-KEY directory.
     */
    static String authorizeCommand(DemoMachine x, String controlKey) {
        String dir = x.port() == 2200 ? "~/.local/share/cochall-demo-vm" : "~/.local/share/cochall-demo-vm-" + x.key();
        return "COCHALL_VM_DIR=" + dir + " COCHALL_VM_SSH_PORT=" + x.port() + " demo-vm/vm.sh authorize-accounts '" + controlKey + "'";
    }

    private String render(Model m, String error) {
        List<Map<String, String>> rows = machines.all().stream().map(x -> {
            String problem = shared.connectionProblem(x);
            return Map.of("key", x.key(), "label", x.label(), "target", x.host() + ":" + x.port(), "fingerprint", SshConnector.fingerprintOf(x.hostKey()), "problem", problem == null ? "" : problem,
                    "authorize", authorizeCommand(x, connector.controlPublicKey()));
        }).toList();
        m.addAttribute("machines", rows);
        m.addAttribute("sharedAccounts", shared.accounts());
        m.addAttribute("controlKey", connector.controlPublicKey());
        m.addAttribute("error", error);
        return "demo";
    }
}
