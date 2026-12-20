package net.classesarecode.triplej.cochall.demo;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** The shared machine's new accounts start with the sample files, as the container demos do. */
class DemoVmFilesTests {
    private static String read(String p) throws Exception { return Files.readString(Path.of(p)); }

    @Test
    void newAccountsGetTheSampleFilesFromTheSkeleton() throws Exception {
        String cloud = read("demo-vm/cloud-init.yaml");
        for (String f : new String[] { "README.md", "servers.csv", "metrics.json" })
            assertThat(cloud).as(f).contains("path: /etc/skel/" + f);
        String vm = read("demo-vm/vm.sh");
        for (String k : new String[] { "@SKEL_README_B64@", "@SKEL_SERVERS_B64@", "@SKEL_METRICS_B64@" }) {
            assertThat(cloud).as(k + " is in the template").contains(k);
            assertThat(vm).as(k + " is filled in by vm.sh").contains(k);
        }
        assertThat(Path.of("demo-vm/skel/README.md")).exists();
        assertThat(Path.of("demo-images/files/servers.csv")).exists();
        assertThat(Path.of("demo-images/files/metrics.json")).exists();
    }

    @Test
    void theReadmeIsAboutTheSharedMachineNotAThrowawayOne() throws Exception {
        String readme = read("demo-vm/skel/README.md");
        assertThat(readme).contains("shared demo machine", "nobody else can", "removed when your demo ends");
        assertThat(readme).as("homes are kept here").doesNotContain("Nothing on it is kept").doesNotContain("thrown away");
        assertThat(readme).as("it still lists what to try").contains("cat servers.csv", "cat metrics.json");
    }
}
