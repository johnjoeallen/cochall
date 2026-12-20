package net.classesarecode.triplej.cochall.ssh;

import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

/** Administrator view of the shared demo machines: the control key to install on each, whether each answers, and who has an account. */
@Controller
@ConditionalOnProperty(name = "shellogue.demo.enabled", havingValue = "true")
class DemoAdminController {

    private final SharedMachineService shared;
    private final DemoMachines machines;
    private final SshConnector connector;

    DemoAdminController(SharedMachineService shared, DemoMachines machines, SshConnector connector) {
        this.shared = shared;
        this.machines = machines;
        this.connector = connector;
    }

    @GetMapping("/admin/demo")
    String page(Model m) {
        return render(m, null);
    }

    /** After a VM has been rebuilt: makes every account again on every machine, with the same uid, so each person's files are theirs again. */
    @PostMapping("/admin/demo/shared/restore")
    String restoreShared(Model m) {
        var failed = shared.restoreAll();
        return render(m, failed.isEmpty() ? null : "Some accounts could not be made: " + String.join("; ", failed));
    }

    private String render(Model m, String error) {
        List<Map<String, String>> rows = machines.all().stream().map(x -> {
            String problem = shared.connectionProblem(x);
            return Map.of("key", x.key(), "label", x.label(), "target", x.host() + ":" + x.port(), "problem", problem == null ? "" : problem);
        }).toList();
        m.addAttribute("machines", rows);
        m.addAttribute("sharedAccounts", shared.accounts());
        m.addAttribute("controlKey", connector.controlPublicKey());
        m.addAttribute("error", error);
        return "demo";
    }
}
