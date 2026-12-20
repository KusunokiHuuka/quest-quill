package dev.questquill.core;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class CoreLogTest {

    @AfterEach
    void reset() {
        CoreLog.reset();
    }

    @Test
    void coreRecordsReachTheSinkFormatted() {
        List<String> got = new ArrayList<>();
        List<Throwable> errors = new ArrayList<>();
        CoreLog.forwardTo((level, name, message, error) -> {
            got.add(level + " " + name + " " + message);
            errors.add(error);
        });
        IOException e = new IOException("disk");
        Logger.getLogger("dev.questquill.core.cache.Something").log(Level.WARNING, "could not write {0}", "f.jsonl");
        Logger.getLogger("dev.questquill.core.Other").log(Level.FINE, "detail", e);
        Logger.getLogger("dev.questquill.core.Other").finest("too fine");
        Logger.getLogger("somebody.else").info("not ours");

        assertEquals(List.of("WARNING dev.questquill.core.cache.Something could not write f.jsonl",
                "FINE dev.questquill.core.Other detail"), got);
        assertSame(e, errors.get(1));
    }
}
