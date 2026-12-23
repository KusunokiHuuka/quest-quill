package dev.questquill.core.service;

import dev.questquill.core.ftbq.SnbtLangReader;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The player's own translations: {@code config/questquill/overrides/<locale>.snbt}, in the
 * format of FTB Quests' lang files ({@code quest.0123456789ABCDEF.title: "..."}), so a part of
 * {@code config/ftbquests/quests/lang/en_us.snbt} can be copied and translated. They win over the
 * pack's own translation and over machine translation.
 *
 * <p>Re-read when the file changes, checked each time the quest book opens.
 */
public final class Overrides {
    private static final Logger LOG = Logger.getLogger(Overrides.class.getName());
    private static final String README = """
            Your own quest translations, shown instead of the pack's translation and the machine translation.

            One file per language, named like Minecraft's locale: ja_jp.snbt, zh_cn.snbt, ...
            Same format as FTB Quests' lang files (config/ftbquests/quests/lang/en_us.snbt):
            copy the entries you want to change from there and translate them.
            Minecraft 1.20.1 has no such file: the id is the quest's (or chapter's) id: "..." in
            config/ftbquests/quests/chapters/<chapter>.snbt.

            {
            \tquest.0123456789ABCDEF.title: "クエストの名前"
            \tquest.0123456789ABCDEF.quest_subtitle: "サブタイトル"
            \tquest.0123456789ABCDEF.quest_desc: ["1 行目", "", "3 行目"]
            \tchapter.0123456789ABCDEF.title: "章の名前"
            }

            Saved changes apply the next time the quest book is opened.

            ----
            自分で直した訳をここに置くと、パック同梱の訳や機械翻訳より優先して表示されます。
            ファイル名は言語ごとに ja_jp.snbt など。書式は FTB Quests の lang ファイルと同じなので、
            config/ftbquests/quests/lang/en_us.snbt から直したい行をコピーして訳してください。
            Minecraft 1.20.1 にはこのファイルがないため、config/ftbquests/quests/chapters/<章>.snbt に
            書かれているクエスト (または章) の id: "..." を使ってください。
            保存後、クエストブックを開き直すと反映されます。
            """;

    public enum Change {
        UNCHANGED,
        LOADED,
        REMOVED,
        FAILED
    }

    private final Path dir;
    /** The entries with the locale they are for, published together. */
    private record Loaded(@Nullable String locale, Map<String, List<String>> entries) {
    }

    private volatile Loaded loaded = new Loaded(null, Map.of());
    private FileTime mtime;
    private String error;
    private int errorLine;

    public Overrides(Path dir) {
        this.dir = dir;
    }

    public Path file(String locale) {
        return dir.resolve(locale + ".snbt");
    }

    /** Entries loaded for the current locale. */
    public int size() {
        return loaded.entries().size();
    }

    @Nullable
    public String lastError() {
        return error;
    }

    /** The line of the file {@link #lastError} is about, from 1; 0 when it is not about a line. */
    public int errorLine() {
        return errorLine;
    }

    /** Reads the file for {@code locale} again if it (or the locale) changed. Main thread. */
    public synchronized Change refresh(String locale) {
        ensureReadme();
        Path f = file(locale);
        FileTime t;
        try {
            t = Files.getLastModifiedTime(f);
        } catch (IOException e) {
            t = null; // no file (or unreadable): no overrides
        }
        Loaded before = loaded;
        if (locale.equals(before.locale()) && Objects.equals(t, mtime)) {
            return Change.UNCHANGED;
        }
        boolean had = !before.entries().isEmpty();
        this.mtime = t;
        this.error = null;
        this.errorLine = 0;
        if (t == null) {
            loaded = new Loaded(locale, Map.of());
            return had ? Change.REMOVED : Change.UNCHANGED;
        }
        try {
            String text = Files.readString(f, StandardCharsets.UTF_8);
            if (text.startsWith("\uFEFF")) {
                text = text.substring(1);
            }
            Map<String, List<String>> entries = Map.copyOf(SnbtLangReader.read(text));
            loaded = new Loaded(locale, entries);
            LOG.info("Quest translation overrides: " + entries.size() + " entries from " + f);
            return Change.LOADED;
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Could not read " + f, e);
            error = e instanceof CharacterCodingException ? "not saved as UTF-8"
                    : e.getMessage() != null ? e.getMessage() : e.toString();
            errorLine = e instanceof SnbtLangReader.SyntaxException s ? s.line : 0;
            loaded = new Loaded(locale, Map.of());
            return Change.FAILED;
        }
    }

    /** For a single-line field: one line as is, several joined with spaces. */
    public Optional<String> string(String locale, String key) {
        List<String> v = get(locale, key);
        return v == null ? Optional.empty() : Optional.of(v.size() == 1 ? v.get(0) : String.join(" ", v));
    }

    public Optional<List<String>> list(String locale, String key) {
        return Optional.ofNullable(get(locale, key));
    }

    public boolean contains(String locale, String key) {
        return get(locale, key) != null;
    }

    @Nullable
    private List<String> get(String locale, String key) {
        Loaded l = loaded;
        return l.entries().isEmpty() || !locale.equals(l.locale()) ? null : l.entries().get(key);
    }

    private void ensureReadme() {
        Path readme = dir.resolve("README.txt");
        if (Files.exists(readme)) {
            return;
        }
        try {
            Files.createDirectories(dir);
            Files.writeString(readme, README, StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOG.log(Level.FINE, "Could not create " + readme, e);
        }
    }
}
