package net.classesarecode.triplej.cochall;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Says at startup which settings are still given by their old names, so they can be renamed. */
@Component
class OldSettingNames implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(OldSettingNames.class);

    @Override
    public void run(ApplicationArguments args) {
        var old = CochallEnvironment.oldNames(System.getenv());
        if (!old.isEmpty()) log.warn("Settings still use old names, rename them: {}", String.join(", ", old));
    }
}
