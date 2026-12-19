# FTB Quest Translate: design

Translates FTB Quests text into Japanese (or another language) inside the game, using PLaMo 3
Translate running locally. Nothing is sent to an external service.

## Principles

- No inference until the player presses `G` in the quest book: no model, no server, no glossary
  build. The only earlier work is loading the cache file when the quest book first opens, and only
  if `autoShowCached` is on (see Phase 2).
- Inference runs in a separate process (`llama-server`). Minecraft's threads never wait on it.
- A line is translated once. The result is cached on disk and reused across modpacks and Minecraft versions.

## Layout

```
core/             Minecraft-independent Java 21 (unit tested). Shared by every port.
  markup/         FTB text formats -> tagged text for the model -> rebuilt line
  prompt/         PFML3 prompt (PLaMo 3's native format), language codes
  engine/         HTTP backends (llama-server, OpenAI-compatible chat)
  runtime/        Phase 3: pinned downloads, install, llama-server process, managed backend
  cache/          JSONL translation cache
  glossary/       mod item/block names (en -> ja) matched per line
  schedule/       priority queue with bounded concurrency
  LineTranslator, QuestTextTranslator
neoforge-1.21.1/  Phase 2: mixin, keys, screen refresh, config. One such module per MC version.
```

## Translation pipeline (core, Phase 1: done)

**Unit.** One FTB line at a time (title, subtitle, each description line, custom task/reward
titles). Lines are not merged into paragraphs: in FTB Quests a line is a layout row and images and
page breaks are lines too, so merging would shift them. Naturalness comes from context instead:
the quest title plus two lines before and one after go into PLaMo's `context` slot.

**Line kinds** follow `TextUtils.parseRawText` in FTB Quests 2101:

| Line | Handling |
|---|---|
| blank, `{image:…}`, `{open_url:…}`, `{@pagebreak}`, `ftb:custom` JSON, unparsable JSON, no Latin letters | passed through |
| `[...]` / `{...}` JSON component | JSON markup |
| anything else | legacy markup |

**Legacy markup** (FTB Library syntax): `&x`/`§x` codes (`0-9a-f k-o r z`), `&#RRGGBB`, `\x`
escapes, `{...}` substitutions. Styled runs become `<1>…</1>`, escapes and substitutions become
atoms `<n/>` copied verbatim. A line that is one styled run gets no tags (the style wraps the
translation). On rebuild, a run that still follows its original predecessor gets its original
codes verbatim; otherwise its codes are recomputed from its cumulative style. Translated text is
escaped so it cannot form codes.

**JSON markup.** The component tree is flattened into runs with their effective style. The model
sees the whole line as one sentence (`See the <1>guide page</1> for details.`), so word order can
change and each tag gets its click/hover events back. `translate`/`keybind`/… components are
atoms. When no text is unstyled, the style covering the most text becomes the untagged base
(a gray italic line with one link becomes `… <1>guide</1>.`, not three tags). Output is
`["", run, …]`. Hover text is not translated yet.

**Tag syntax** is a setting; `<1>` is the default because it survived best in Phase 0 (`[1]` is
1–2 points worse on every model). Parsing accepts full-width brackets, digits and slashes (`＜１＞`).
Punctuation escapes (`\&`, `\{`) reach the model as the plain character; translated text always
has `& § { } \` escaped (and a space after `&` too, as pack authors write `\&\ `).

**Fallback ladder** per line:
1. translate with tags, every tag required;
2. retry at temperature 0.3, a dropped styled tag tolerated (atoms are always required);
3. translate without styled tags: inner styling is lost (cached as `stripped`);
4. keep the original (not cached, so it is retried next time).

Output that is empty or more than 6x the source length is rejected (runaway generation).
Newlines in the output are joined. A server error fails the request instead of returning text.

**Prompt.** Raw PFML3, as the official chat template renders it:
`dataset/translation` → `context` → `glossary` → `input lang=en` → `output lang=ja form=polite`.
The template passes a user message that starts with the PFML3 prefix through verbatim, so the same
string serves `/completion` (llama-server) and `/v1/chat/completions` (LM Studio, llama-server
`--jinja`). Ollama is not supported: the mod runs its own llama-server, so nobody needs it.

**Cache.** Key = SHA-256 of (prompt version, model, languages, form, tag syntax) + the exact
source line. Not keyed by quest id, so pack updates re-translate only changed lines. Stored as
append-only JSONL in a shared folder (`%LOCALAPPDATA%\ftbqtranslate\cache\`), last write wins,
compacted when it grows 1.5x past its entries. A lock file serializes writers across game
instances; a torn last line from a crash is skipped and never swallows the next append. The
glossary is not in the key; a forced re-translation (`Ctrl+G`) overwrites an entry.

**Glossary.** From all mods' `en_us`/`ja_jp`: only `item. block. fluid. entity. effect.
enchantment. biome.` keys, no tooltips or descriptions, 3–48 chars, target not ASCII, most common
translation wins (vanilla counts double). Matched per line by whole words, longest first, plurals
and possessives allowed. A single-word term matches only when it is the whole text (a title), or
capitalised mid-sentence and not next to another capitalised word (avoids "Light", and "Beam" in
"Beam Optics"). At most 16 terms per line. Continuum 2: 12,081 terms from 339 jars + vanilla in
0.5 s; it changed 73 of 200 sampled lines, mostly to the mods' official names.

**Scheduling.** One dispatcher thread (minimum priority), concurrency = server slots (default
2). Interactive (`G`) jumps ahead of batch (`Shift+G`); queued batch jobs can be cancelled per
chapter. Requests for the same line share one call.

## Minecraft side (Phase 2, 1.21.1 NeoForge: done)

Module `neoforge-1.21.1/` (ModDevGradle; FTB Quests/Library/Architectury are compile-only from
their Maven repositories). Client-only mod; `core` is shipped inside the mod jar.

- Mixin at the head of `TranslationManager.getStringTranslation` /
  `getStringListTranslation` (`TranslationManagerMixin` → `QuestTextHook`). Never active for the
  server-side quest file or in edit mode; otherwise the editor would load Japanese text and save it
  into `en_us`.
- Per field (title, subtitle, description, task/reward titles), in this order:
  1. the pack's own text in the target locale wins (also when the game runs in another language);
  2. otherwise the cached PLaMo translation of the source text (the quest file's fallback locale,
     normally `en_us`), line by line; lines not cached yet stay original;
  3. a quest switched to `ORIGINAL` shows the source text, official translations included, so `G`
     also works as "show me the English" on packs that ship a translation.
  A quest whose pack has an official title but no description shows the official title and the
  PLaMo description.
- Resolved text is memoised per object field and dropped whenever a translation arrives, a state
  changes or the config changes, so repeated lookups cost a map read.
- `G` in the quest screen: translate the open quest, or switch it between translated and original
  (see `autoShowCached`). `Shift+G`: the whole chapter. `Ctrl+G`: re-translate ignoring the cache.
  Ignored while a text field (search box) has focus. Rebindable.

### Showing cached translations: `autoShowCached`

| setting | values | default |
|---|---|---|
| `autoShowCached` | `true` / `false` | `true` |

Each quest object has a display state, kept in memory per game session:
`DEFAULT` (no choice made), `TRANSLATED` or `ORIGINAL`.

- **`true`.** A `DEFAULT` object counts as translated. Every field with a cached translation is
  shown translated without pressing anything, so after `Shift+G` the whole chapter reads in
  Japanese. `G` on the open quest:
  - some field still has no cached translation → translate the missing fields (state
    `TRANSLATED`);
  - all fields cached and the quest shows them → `ORIGINAL` (show the English text);
  - quest is `ORIGINAL` → `TRANSLATED`.
- **`false`.** A `DEFAULT` object counts as original, as in the first design: each quest shows
  English until `G` is pressed, and `G` switches it between `TRANSLATED` and `ORIGINAL` (translating
  first when needed). `Shift+G` marks every quest in the chapter `TRANSLATED`.
- The mixin reads the cache only through `LineTranslator.cached` (in-memory map, safe on the render
  thread); it never starts a translation by itself.
- With `true`, the cache file is loaded off-thread the first time the quest book opens. Until it is
  loaded, quests show the original text and refresh when it is ready. No model, server or glossary
  is started.
- Changing the setting resets every object to `DEFAULT` and clears the FTB cached text
  (`clearCachedData()` on the quest file) so the book redraws.
- When a result arrives, on the main thread (at most once per tick): `clearCachedData()` on the
  quest, then `refreshViewQuestPanel()` / `refreshQuestPanel()`. Chapter batches refresh per quest.
- Small overlay at the bottom of the quest book (z 2500, above FTB's 2000 + tooltips): "翻訳中
  3/12", notices ("open a quest first", "edit mode"), errors ("cannot reach the server at …",
  10 s). On the first failure of a quest the rest of its queued lines are cancelled.
- G on a quest the server could not translate retries the missing lines.
- Per-pack overrides: `config/ftbqtranslate/overrides/ja_jp.snbt` (Phase 4) beat the cache.

## Translation language independent of the game language (Phases 2 and 4)

Use case: play in English, with English item names (matching JEI and guides), but read quest
text in Japanese. Two settings:

| setting | values | default |
|---|---|---|
| `targetLanguage` | `auto` (= game language) or a Minecraft locale such as `ja_jp` | `auto` |
| `itemNames` | `game` (names as the game shows them) or `translated` (names in the target language) | `game` |

**`targetLanguage` (Phase 2).**
- `auto`: translate into the game language; nothing to do when the game language is the quest
  source language.
- Explicit: always translate into that language, whatever the game language is.
- The mixin's "official translation wins" check looks at the FTB table of the *target* locale,
  not the game locale. With the game in `en_us` and target `ja_jp`, the `en_us` table has every
  key, so checking the game locale would block every translation. A pack's own `ja_jp` text
  is still shown when it exists, even though the game runs in English.
- `TranslatorSettings.targetLang` comes from this setting (via `LanguageCodes.fromMinecraft`),
  not from the game locale.
- FTB Quests syncs only `en_us`, the fallback and the game language to the client. With an explicit
  target, the mod sends FTB's own `RequestTranslationTableMessage(target)` once per session, right
  after joining: when a table arrives FTB rebuilds an open quest book, which would close the viewed
  quest, so it must not happen when the book is first opened.
- Overlay and messages stay in the game language.

**`itemNames` (Phase 4, with the glossary).** The glossary maps each name to how the player sees
it in game:
- `game` with the game in English: glossary entries are identity pairs (`Fusion Reactor` →
  `Fusion Reactor`), so the Japanese text keeps the English names the player sees in JEI.
  Needs a `GlossaryIndex` build mode that accepts target == source and ASCII targets, built from
  the game-language map alone.
- `game` with the game in Japanese, or `translated`: the current behaviour (`en_us` → `ja_jp`
  names).
- The mode changes the output, so it joins the cache fingerprint (`TranslatorSettings`, bump
  `PROMPT_VERSION`). The glossary contents themselves stay out of it.
- Measure before shipping: bench run with identity entries, counting how often PLaMo keeps the
  English names verbatim (PHASE0-style, 2B and 0.8B). If it is unreliable, protect names as atoms
  instead.

## Inference server (Phase 3: done)

`core/runtime/` (Minecraft-independent, unit tested; `ManagedServerIT` runs it against a real
llama-server with `-Pftbq.home=<folder with runtime and 2B model>`). Config `[engine] mode`:
`MANAGED` (default) or `EXTERNAL` (own llama-server / LM Studio, `[external]` section).

- Default model 2B Q4_K_M; 8B and 0.8B selectable (`pfnet/plamo-3-translate-{size}-GGUF`).
  See [PHASE0.md](PHASE0.md) for the numbers behind every default here.
- Official llama.cpp build, pinned to a tested release (never "latest"): `b13513`
  (`RuntimeCatalog`). Every archive and model has its SHA-256 pinned in code (GitHub's asset
  digests, Hugging Face's LFS hashes); nothing is used unless it matches.
  | accelerator | Windows x64 | Linux x64 | macOS arm64 |
  |---|---|---|---|
  | `AUTO` / `VULKAN` | vulkan zip (30 MB) | vulkan tar.gz | Metal build |
  | `CUDA` | cuda 12.4 + cudart (~800 MB) | cuda 12.8 + cudart | — |
  | `CPU` | cpu zip, `-ngl 0` | cpu tar.gz | same build, `-ngl 0` |
  Windows/Linux arm64 have Vulkan and CPU builds; other platforms must use `EXTERNAL`.
- Shared folder (`SharedPaths`): `runtime/<build>-<variant>/` (+ `install.properties`: build,
  archive hashes, server path), `runtime/dl/` (archives while installing, deleted after),
  `models/<file>.gguf` (+ `.verified`: hash, size, mtime, so a 5 GB model is hashed once),
  `download-consent.txt`, `servers/<game pid>.pid`, `cache/`.
- `Downloader`: `.part` file resumed with HTTP Range (restarts if the server ignores Range),
  SHA-256 while downloading, stall watchdog (60 s without bytes → reconnect and resume), up to 4
  attempts; a hash mismatch deletes the file and is never retried. A file that is already
  present with the right size is hashed instead of downloaded (this is how an existing model is
  adopted). Free disk space is checked first (download + 10% + 200 MB).
- `Archives`: zip and a minimal tar.gz reader (ustar, GNU long names, pax paths, symlinks, exec
  bits). Entries and symlinks that would leave the target folder are rejected. Extraction goes
  to a temp folder that is renamed into place, so a half-extracted runtime is never used.
- Consent: before the first download the quest book shows what will be downloaded (only the
  missing bytes), where to, and the model license (PLaMo Community License, link button).
  Agreeing writes `download-consent.txt` in the shared folder: asked once per computer. Nothing
  is asked when the files are already there.
- `llama-server -m … --host 127.0.0.1 --port <free> -c <1024 × slots> --parallel <slots>
  -ngl <gpuLayers, 99> --no-webui --prio -1`, started on the first request after `G`, never
  before: opening the quest book does not touch the GPU. Requests made while it installs or
  starts wait for it; the overlay shows "downloading 45% (812 MB / 1.7 GB)", "checking",
  "unpacking", "starting".
- After `/health` answers 200, one tiny request warms it up (Vulkan shader compile).
- Stops after `idleMinutes` (default 5) without requests, freeing VRAM, and with the game
  (`GameShuttingDownEvent`, plus a JVM shutdown hook). A server that dies is restarted by the
  next request; a failed start is not retried for 10 s, so one `G` does not start it 20 times.
- Crash cleanup: each game writes `servers/<game pid>.pid` with its server's pid. Before
  starting, servers whose game process is gone are stopped, but only after `ProcessHandle`
  confirms the pid is still a `llama-server` (pids get reused). Several game instances can each
  run their own server.
- Server output: `<game dir>/logs/ftbqtranslate-llama-server.log` (per instance).
- Verified in game (`runDevtest`, label `managed`): consent screen → 30 MB runtime download → 2B
  model adopted by hashing → start → translations, ~8 s from `G` to the first text on an RTX
  4070 Ti SUPER; second launch starts without any prompt. `ManagedServerIT`: idle stop after 4 s,
  restart on demand, close stops the server, an orphaned server of a "crashed game" is stopped.

## Phases

0. **done** ([PHASE0.md](PHASE0.md), `bench/`). Open: VRAM next to a running game (needs the
   player).
1. **core** — done. `gradlew :core:test` (117 tests, plus opt-in corpus and real-server tests). With
   `-Pftbq.lang=<en_us.snbt>` it also round-trips a whole modpack (Continuum 2: 4,596 lines, all
   rendering identically; 4,268 of 4,270 legacy lines byte-identical). Checked end to end against
   PLaMo 3 2B on the whole pack in Phase 0: 4,281 of 4,282 lines translated with tags intact.
2. **Minecraft side** — done. External server (llama-server or OpenAI-compatible, URL in
   `config/ftbqtranslate-client.toml`), `G` for one quest, `targetLanguage`, `autoShowCached`,
   NeoForge's generic config screen. Checked in game with `gradlew :neoforge-1.21.1:runDevtest`
   (see "In-game check" below) against PLaMo 3 2B: English game + `ja_jp` target, Japanese game,
   a partial official `ja_jp`, `autoShowCached` off, and a stopped server.
3. **Managed server** — done. Pinned llama.cpp + model download with consent, resume and SHA-256
   checks, start on first `G`, warm-up, idle stop, crash cleanup, progress overlay.
4. Glossary from language files (with `itemNames`), `Shift+G`, `Ctrl+G`, config screen, overrides.
5. Optional `lang/ja_jp.snbt` export so pack authors can ship translations; ports.

## In-game check (development)

`gradlew :neoforge-1.21.1:runDevtest` starts a dev client with `-Dftbqtranslate.devtest=true`
(`src/devtest`, not in the release jar). It creates a flat creative world, and for each test quest
opens it, takes a screenshot, presses `G` through the real keyboard handler, waits for the
translation, screenshots again, presses `G` again, and writes what the book shows to
`run/devtest/devtest/<label>-report.txt`. Then it quits.

- Quest data: copy a pack's `config/ftbquests/quests` to `neoforge-1.21.1/run/devtest/config/ftbquests/`.
  Tasks that need the pack's other mods can crash the dev server (fluid tasks did); strip them
  from the copy.
- `options.txt` (`lang:`), `config/ftbqtranslate-client.toml` in `run/devtest` select the case.
- Properties: `-Pdevtest.quests=<hex ids>`, `-Pdevtest.count=3`, `-Pdevtest.label=<name>`,
  `-Pdevtest.home=<dir>` (translation cache, default `run/devtest-home`, never the shared one).
- `MANAGED` mode (default) installs into `run/devtest-home`: the first run shows the consent screen
  (the test accepts it) and downloads. Hard-link an existing model into
  `run/devtest-home/models/` to skip the 1.8 GB download (it is then only hashed). `EXTERNAL`
  mode needs a server at `serverUrl`.

