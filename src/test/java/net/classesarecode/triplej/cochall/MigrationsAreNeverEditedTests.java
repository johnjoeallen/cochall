package net.classesarecode.triplej.cochall;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Flyway checks a checksum of every migration a database has already run, comments included, and refuses to start when a file has
 * changed since. So a migration that has been released is never edited, not even to fix a typo or to rename the product in a comment
 * (that is what broke a deploy once). To change the schema, add a new migration, and add its fingerprint here.
 */
class MigrationsAreNeverEditedTests {

    private static final Map<String, String> RELEASED = Map.ofEntries(
            Map.entry("V1", "137406a5ab62fb55ccbc6a647e0e3c7e01add2b6a644c15c95db5a4dcc674de8"),
            Map.entry("V2", "485222d5d26f0abce1d495178a5defd85ab7a096e6c186c700aebc01676d6f2f"),
            Map.entry("V3", "400d774a65385fab9a39032ad4744ec417c9456cf1fe23aa336bbc2ef1335ecf"),
            Map.entry("V4", "e2dae16d70257afef7d16e0dcf14c17ab721ea6a2daf6a976f1f158df5bf3fcb"),
            Map.entry("V5", "d7759e6d34b4bca6077ff8024343b42d73463f8afca7ff1328abd19c037a80a1"),
            Map.entry("V6", "4c16e89cb1242c4e6a4729c8f585aa4c0a3f1f3e98902f747248b28211017d19"),
            Map.entry("V7", "0d5da627a17d529b4b704be08dd7414481fd4dd0d53fb53285eb6a2616d05c70"),
            Map.entry("V8", "1111064bc8ecf44def3d68e543d478734d3e90cf15e3cb527d0e3ff9003c3ccd"),
            Map.entry("V9", "26c84d72cbc6de6ca3c6cbc444dfa219ba7e9c1122b8ff251800932d2d9a4e0a"),
            Map.entry("V10", "6fb83a6e4cb8b196c5a63d01300dc96d0c92148afabbfae9ef4965feefdb26ac"),
            Map.entry("V11", "fb824cfe53826ffbd8a0a725a9eaf32c30084208b3953143ed433136a49d67ce"),
            Map.entry("V12", "9e41a8a5ed2706c424522d817054b8800fa4d6316363b4fdaada003edb047afb"),
            Map.entry("V13", "88265db6d429dff03f88ff2fc0538aa73452873813a0006e58c75f51f8db088a"),
            Map.entry("V14", "8ec941778fbf6daf80df36242b20e899ff3e4b76342ecbbd9bf66a1dfa8ca1d1"),
            Map.entry("V15", "699411454b690e2e56779df6f9e6ca1905ff997bb93dbbc113a6f47a5254aa94"),
            Map.entry("V16", "e86024efe831a5719a94ef76869c0c2feec2717350008cc9adc7e6112cd23778"),
            Map.entry("V17", "eba1a2e9b821739da7ba5587dece8e797367b8a303eac0dbde6ec7fffeedb697"),
            Map.entry("V18", "a1de551f299e375c06eee7fa3c7212091370836b73b9d80c53a27ef12a2dc839"),
            Map.entry("V19", "9b1e26652f306017d104edd561776f39206d667a425e8742a7be980ce58eb78a"),
            Map.entry("V20", "6706c5cc931cac4d0faa8e4b2fe1a8069ebd01ac24278eb3b3362cbb56fda80d"),
            Map.entry("V21", "d24f428a3cdc359e8b875e72e63d82dc8b64671fb5ebd8f3ef3b3bc858cedb94"),
            Map.entry("V22", "dbd089ac549f75ee0f4b058783ede6830737fa84cd824ba024efe3439abeafe8"),
            Map.entry("V23", "8f126cdac1423bf53c7ea58333ce346b62a7bd7a706bc48204e73c398d985f80"),
            Map.entry("V24", "126b7567753580400c0cba495685ca5968a8f3c392f059e2f9d7effc49dedd49"),
            Map.entry("V25", "f6413ada152458c962e7a1ef9cddfda0b3cc1a252b833c738af082c4d273b3ca"),
            Map.entry("V26", "dd54818fd066b46d31b443f6aa508ed4ca2278f03fb9f20a416bb8c989c5f17f"));

    @Test
    void everyMigrationIsExactlyAsReleasedAndANewOneIsListedHere() throws Exception {
        Map<String, String> found = new TreeMap<>();
        for (Resource r : new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/V*.sql")) {
            String name = r.getFilename();
            String version = name.substring(0, name.indexOf("__"));
            found.put(version, sha256(r));
        }
        assertThat(found.keySet()).as("a new migration needs its fingerprint added to RELEASED in this test").containsExactlyInAnyOrderElementsOf(RELEASED.keySet());
        for (var e : found.entrySet()) {
            assertThat(e.getValue()).as("%s was edited after it was released: Flyway will refuse to start on a database that already ran it. Revert the edit and put the change in a new migration.", e.getKey())
                    .isEqualTo(RELEASED.get(e.getKey()));
        }
    }

    private static String sha256(Resource r) throws IOException, java.security.NoSuchAlgorithmException {
        try (var in = r.getInputStream()) { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes())); }
    }
}
