# Quest Quill: design

Translates FTB Quests quest books and GuideME guides inside the game into any of the 53 languages
PLaMo 3 Translate supports, using it locally. Nothing is sent to an external service. Japanese is the language it
was first built and measured for; nothing in the pipeline is specific to it (see "Languages").

Formerly "FTB Quest Translate" (mod id `ftbqtranslate`). On first start the renamed mod moves the
old config file (`ftbqtranslate-client.toml`) and `config/ftbqtranslate/` to their new names.

**Where files go.** Everything the mod writes is in the game instance: `<game dir>/questquill/`
(translation cache, llama.cpp runtime, models, download consent), `config/`, and the server log
in `logs/`. Deleting the instance leaves nothing behind. The price: each instance downloads its
own model. (`QUESTQUILL_HOME` picks another folder, for development runs.)

Up to 0.1.1 the cache, runtime and models were in one folder shared by every instance
(`%LOCALAPPDATA%\questquill`, or `ftbqtranslate` before the rename; `~/Library/Application
Support/…` or `$XDG_DATA_HOME`/`~/.local/share/…` elsewhere). On start (on the io thread, before
the cache loads) the mod moves that folder's `models/` and `runtime/` into the instance, file by
file where the instance has none yet, and deletes the rest. On one drive each move is a rename;
across drives a file is copied as `<name>.part` and renamed when complete, so a copy cut short
by closing the game never passes for the file (and its original is not deleted). The old
cache is dropped: it mixed every instance's text and cannot be split. Whatever is in use (a game
still running an old version) stays and is tried again at the next start. Not done when
`QUESTQUILL_HOME` is set.

## Principles

- No inference until the player presses `G` in the quest book: no model, no server, no glossary
  build (the glossary is built right before the first translation). The only earlier work is loading the cache file when the quest book first opens, and only
  if `autoShowCached` is on (see Phase 2).
- Inference runs in a separate process (`llama-server`). Minecraft's threads never wait on it.
- A line is translated once. The result is cached on disk in the instance and reused from then on.

## Layout

```
core/             Minecraft-independent, compiled for Java 17 (unit tested). Shared by every port.
  markup/         FTB text formats -> tagged text for the model -> rebuilt line
  prompt/         PFML3 prompt (PLaMo 3's native format), language codes
  engine/         HTTP backends (llama-server, OpenAI-compatible chat)
  runtime/        Phase 3: pinned downloads, install, llama-server process, managed backend
  cache/          JSONL translation cache
  glossary/       mod item/block names (en -> ja, or en -> en with translateItemNames OFF) matched per line
  schedule/       priority queue with bounded concurrency
  service/        TranslatorService (cache, glossary, overrides, backend), Langs, Overrides,
                  GlossaryCache; the port gives it ServiceSettings and a GlossaryCache.Source
  LineTranslator, QuestTextTranslator, CoreLog (java.util.logging -> the game's log)
neoforge-1.21.1/  Phase 2: mixins, keys, screen refresh, config. One such module per MC version.
  client/         TranslateUi (keys, overlay, engine start, sending), config screens,
                  ConfigSettings + GlossaryLoader (what core's service reads from the game)
  client/         TranslateController + QuestTextHook: FTB Quests (only when it is loaded)
  client/guide/   GuideController + GuideHook + GuideMarkdown: GuideME (only when it is loaded)
  mixin/          per book mod; QuillMixinPlugin applies each set only when its mod is there
compat/           compares the finished jars with the oldest and newest supported book mods (not shipped)
```

## Translation pipeline (core, Phase 1: done)

**Unit.** One FTB line at a time (title, subtitle, each description line, custom task/reward
titles). Lines are not merged into paragraphs: in FTB Quests a line is a layout row and images and
page breaks are lines too, so merging would shift them. Naturalness comes from context instead:
the quest title plus two lines before and one after go into PLaMo's `context` slot.
The other way round, a plain line holding several paragraphs (`\n` inside it) is cut at its line
breaks when it is over 600 characters, or when its tags did not survive as a whole: 2B lost the
tags of 10 of ATM10's 37 longest texts, but of only 1 paragraph in 128. The result is one line again.

**Line kinds** follow `TextUtils.parseRawText` in FTB Quests 2101:

| Line | Handling |
|---|---|
| blank, `{image:…}`, `{open_url:…}`, `{@pagebreak}`, `ftb:custom` JSON, unparsable JSON, no letters at all, already in the target language (see "Languages") | passed through |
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
append-only JSONL in the instance (`questquill/cache/translations.jsonl`), last write wins,
compacted when it grows 1.5x past its entries. A lock file serializes writers (two games
started from one instance); a torn last line from a crash is skipped and never swallows the next append. The
glossary is not in the key; a forced re-translation (`Ctrl+G`) overwrites an entry. A line the
chosen model has not translated shows another model's saved translation (`LineTranslator.cached`:
8B, 2B, 0.8B, then an own server's), so changing the model does not turn the book back to the
original; it still counts as missing, so `G` or `Shift+G` replaces it. Only the model may differ:
with another form or name setting the old text is not shown. The
settings screen's first page has "Translation cache: Delete all" (after a confirmation). It
first drops the queued requests of running batches (so a chapter being translated does not
fill the cache again), then, under the file lock, empties the file and only then the map (a
file that cannot be emptied leaves both as they were; a batch being flushed cannot come back),
then resets what is shown as a config change does. Lines already sent to the server are kept.

**Glossary.** From all mods' `en_us`/`ja_jp`: only `item. block. fluid. entity. effect.
enchantment. biome.` keys, no tooltips or descriptions, 3–48 chars, target not ASCII, most common
translation wins (vanilla counts double). Matched per line by whole words, longest first, plurals
and possessives allowed. A single-word term matches only when it is the whole text (a title), or
capitalised mid-sentence and not next to another capitalised word (avoids "Light", and "Beam" in
"Beam Optics"). At most 16 terms per line. Continuum 2: 12,081 terms from 339 jars + vanilla in
0.5 s; it changed 73 of 200 sampled lines, mostly to the mods' official names.

In game (Phase 4, `GlossaryLoader`) the same files are read through the resource manager
(`lang/<locale>.json` of every namespace, resource packs included, later packs winning, as
`ClientLanguage` does), on the io thread, when the first translation is requested. Translations
wait for it (≈0.7 s for 340 mods), because the glossary is not in the cache key: a line translated
without it would stay that way. Dropped on every resource reload (resource packs, game language),
rebuilt on next use.

**Scheduling.** One dispatcher thread (minimum priority), concurrency = server slots (default
2). Interactive (`G`) jumps ahead of batch (`Shift+G`); queued batch jobs can be cancelled per
chapter. Requests for the same line share one call.

## Languages

`core/prompt/Languages` lists the 53 languages of the model card, each with its scripts, whether
it puts spaces between words, and an output-token factor. Everything language-specific goes
through it; no code path checks for Japanese except the `form` option, which only Japanese has.

- **Supported only.** A Minecraft locale maps to a PFML code (`zh_cn` → `zh-hans`, `fil_ph` →
  `tl`, else the part before `_`). Codes outside the 53 are refused with a message naming the
  language. Measured on 2B: asked for `pt` it answers in Vietnamese, `uk` in Italian, `cs` in
  Hungarian, `el` in Spanish, `da` in Thai, so attempting them would show the wrong language.
  Of Minecraft 1.21.1's 144 locales, those of the 53 languages work (all English, Spanish,
  French, German, Dutch, Chinese variants, ...); Portuguese, Turkish, Ukrainian, Swedish, Czech,
  Finnish, Greek, Romanian, Danish, Norwegian and the joke/constructed locales do not.
- **Already in the target language.** A line passes through when it has letters of the target's
  script and none of the source's (kana for Japanese, Han without kana/Hangul for Chinese, Hangul
  for Korean, the script otherwise). Two languages that share a script (English and French) cannot
  be told apart, so such lines are translated. Lines with no letters at all always pass through.
  (Phase 1 passed through every line without a Latin letter, which only works for English
  sources.)
- **Source language.** Declared from the quest file's fallback locale. A line not written in it
  (Chinese text in an `en_us` file) is sent without a source language, so the model detects it.
- **Output length.** The token budget per line is `source chars × factor + 32`. Factors are the
  measured maximum tokens per source character over three quest lines on 2B, × 1.5, at least 1:
  1 for Japanese, Chinese and most European languages; Korean 1.75, Hindi 3.25, Tamil 4, Khmer
  5.5, Telugu 7, Malayalam and Sinhala 8, Burmese 8.5. The old fixed `chars + 32` would have cut
  off about 15 languages. The managed server's context per slot follows the target language
  (2048 → 8192 for Burmese; the server restarts when the target changes). VRAM cost is small:
  2B with 2 slots used +1,747 MiB at a 2,048-token context and +1,974 MiB at 16,384.
- **Cut-off output** (`stop_type: limit`, OpenAI `finish_reason: length`) is a failed attempt: it
  is retried and then left original, never cached. So is a line too long for the context
  (llama-server's HTTP 400 `exceed_context_size_error`): it does not stop the rest of a chapter.
- **Joining lines** in an answer uses no space for Japanese, Chinese, Thai, Khmer and Burmese.
- **Spaces between Japanese or Chinese words** are dropped (`markup/CjkSpaces`): translating an
  English name word by word ("Electric Blast Furnace metal"), the model sometimes keeps its spaces
  ("電気 溶鉱炉 金属"). A space goes when the nearest characters on both sides are CJK, tags looked
  through; next to Latin text or digits it stays, and names put back by `NameGuard` keep their own
  spelling. Thai, Khmer and Burmese are left alone: their spaces separate phrases.
- **Glossary**: for a non-Latin target, a name not written in its script is an untranslated
  entry and skipped (`Anvil` in a Korean file); for Latin targets only names identical to the
  source are. Target names may be one character long (金床 has two), source names need three.
  Matching assumes a source with spaces between words and capitalised names, i.e. English or
  another European language.
- Not localized yet: the mod's own messages exist in English and Japanese only; other game
  languages see English.

## Minecraft side (Phase 2, 1.21.1 NeoForge: done)

Module `neoforge-1.21.1/` (ModDevGradle; FTB Quests/Library/Architectury are compile-only from
their Maven repositories). Client-only mod; `core` is shipped inside the mod jar.

- Mixin at the head of `TranslationManager.getStringTranslation` /
  `getStringListTranslation` (`TranslationManagerMixin` → `QuestTextHook`). Never active for the
  server-side quest file or in edit mode; otherwise the editor would load Japanese text and save it
  into `en_us`.
- Per field (title, subtitle, description, task/reward titles), in this order:
  1. the pack's own text in the target locale wins (also when the game runs in another language).
     Zero width spaces in it are dropped for display (`InvisibleSpaces`, both ports): Minecraft's
     font draws them as a box saying "ZWSP";
  2. otherwise the cached PLaMo translation of the source text (the quest file's fallback locale,
     normally `en_us`), line by line; lines not cached yet stay original;
  3. a quest switched to `ORIGINAL` shows the source text, official translations included, so `G`
     also works as "show me the English" on packs that ship a translation.
  A quest whose pack has an official title but no description shows the official title and the
  PLaMo description.
- Resolved text is memoised per object field and dropped whenever a translation arrives, a state
  changes or the config changes, so repeated lookups cost a map read.
- `G` in the quest screen: translate the open quest, or switch it between translated and original
  (see `autoShowCached`). Ignored while a text field (search box) has focus. Rebindable.
- `Shift+G` (Phase 4): the selected chapter (its title, subtitle and every quest) at batch
  priority, so a `G` on another quest jumps ahead. Every quest of the chapter is set to
  `TRANSLATED`. Pressed again while it runs: cancels the queued lines (the 1–2 in flight finish).
  Pressed when everything is cached: shows the chapter translated; if it was shown translated
  already, asks whether to translate the remaining chapters (the visible ones with missing lines,
  from the next one on). The overlay shows "翻訳中 x/y (Shift+G で中止)", the key only where it
  would stop what runs.
- Remaining chapters (0.4.0): one batch, sent chapter by chapter, since preparing the prompts of a
  whole book at once would freeze the game. `Shift+G` on any chapter stops it; asking again goes on
  with what is left. A failure ends it (the overlay says why), and so does edit mode or another
  language in the middle: the rest is not what was asked for.
- `Ctrl+G` (Phase 4): the open quest again with `force`, replacing its cache entries (official and
  override fields are left alone), for a line that came out wrong. The same prompt at temperature 0
  gives the same text (29 of 30 lines), so a line that has a translation is asked at 0.3, then 0.5,
  then 0.7, until the answer is none of those turned down this session (`LineTranslator.another`):
  51 of 66 real ATM10 lines changed, all with their styling; short names mostly stay. A
  translation with its styling is never replaced by one without. Nothing new: the old one stays
  and the overlay says so.
- Key matching uses the modifier bits of the key event, not the keyboard state, with
  NeoForge's `KeyModifier` on the mappings (`Ctrl` is `Cmd` on macOS), so all three are rebindable
  in the controls screen.

Both book mods are optional (`neoforge.mods.toml`: `type = "optional"`). Their glue is only
created when the mod is loaded (`FtbQuestsSupport`, `GuideSupport`), and their mixins are only
applied then (`QuillMixinPlugin`), so the mod starts with either, both or neither (checked with
`-Pdevtest.without=ftbquests,guideme`). What both share is in `TranslateUi`: the three keys, the
overlay, the consent screen, loading the cache and sending lines with progress.

**Versions of the book mods.** Compiled against one version, used with many: a method that an older
one lacks compiles fine and crashes the game when it is reached (0.4.0 did, on FTB Quests before
2101.1.13 and GuideME before 21.1.21). `gradle.properties` therefore names the oldest supported
versions (`..._min_version`) next to the ones compiled against, and `gradlew check` compares the
finished jars with both (`compat/`: every class, method, field and mixin target must exist). FTB
Quests older than that is refused by the loader (`versionRange`); with an older GuideME only guides
are off.

### Guide books (GuideME)

GuideME guides (AE2, Modern Industrialization, the Continuum Field Manual, ...) are Markdown pages
with MDX-style tags (`<Color id="aqua">`, `<ItemLink id=".."/>`, `<Column>`), parsed by GuideME
into an mdast tree and compiled to a document when a page is shown.

- **Lines.** Every paragraph, heading and table cell is one line (`GuideMarkdown`), written as the
  same JSON text component an FTB Quests line can be, so the whole pipeline applies unchanged:
  tags, `NameGuard`, glossary, retries, cache. Each run of text is a component; the inline
  elements around it (emphasis, strong, links, `<Color>` and other tags with content) are its
  style, written as `"insertion": "qq:<n>"` naming the chain of elements. Anything else in the
  line (`<ItemLink/>`, inline code, images, breaks) is an atom: `{"keybind": "qq@<n>"}`, a
  placeholder for the model that comes back unchanged. Block containers (`<Column>`, lists, block
  quotes, tables) are walked into; code blocks and block tags with no text are left alone. A soft
  line break inside a paragraph becomes a space.
- **Showing.** `MutableGuideMixin` routes `getParsedPage` through `GuideHook`: a page shown
  translated is parsed again from its source (the original tree is shared with GuideME's search
  and other screens) and every block whose translation is cached is rebuilt from it, each run in
  fresh copies of its elements (adjacent runs share them); blocks not translated yet stay
  original. The page's navigation title (frontmatter) is a line of its own; the sidebar is built
  from pages with translated titles (`ModifyArg` on `NavigationTree.build` in `buildNavigation`)
  and rebuilt when titles arrive. Built pages are memoised until a translation, state or config
  changes.
- **Keys.** In a guide screen: `G` the open page (and its title), with the same states as quests
  (`autoShowCached`, `G` again for the original); `Shift+G` the whole guide at batch priority,
  cancellable; `Ctrl+G` the page again with `force`. The context of a block is the page title and
  its neighbouring blocks, as for quest description lines.
- **Languages.** The source is the language GuideME loaded the page in (`en_us`, or the game
  language when the guide ships a translated page). A page already in the target language is
  never translated. With an explicit `targetLanguage` that differs from the game language, a
  guide's own translated pages are not used (GuideME only loads the game language's).
- Not translated: text inside tag attributes (tooltips, recipe or scene annotations), and
  GuideME's search index, which keeps the original text.
- GuideME's internals are hooked, so the mixins are only applied for the versions they fit
  (`QuillMixinPlugin.GUIDEME_RANGE`: 21.1.1 and later 21.1.x; the first release knew no page
  languages); with another version guides are left alone and the game still starts. A page title is
  replaced by copying the `FrontmatterNavigation` record with whatever parts it has: 21.1.21 added
  one, and up to 0.4.0 naming it crashed the game on every GuideME before. A method missing all the
  same (`LinkageError`) turns guide translation off instead of ending the game.
- Checked in game (`-Pdevtest.script=guide`, a small test guide in `src/devtest/resources`):
  `G` translated the page with its emphasis, link, `<ItemLink/>`, inline code and table intact,
  and its sidebar title; `G` again showed the original; `Shift+G` translated all three pages and
  every title. On a copy of the Continuum Field Manual (as a resource pack in `run/devtest`) the
  start page and "What Caused the Collapse" came out translated, headings and sidebar included.

### Line wrapping of Japanese and Chinese text

Minecraft's `StringSplitter` wraps only at spaces, and at the overflowing character when the line
has none. Translated text mixes the two, so a line ended early at the last space, or a name like
"Iron Ingot" was split across two lines. `LineBreakFinderMixin` keeps the game's break finder and
asks `core/display/LineBreaks` where the line may end:

- between any two characters where one is CJK, except before closing punctuation and small kana
  (、。」ゃ...) or after opening punctuation (「（...);
- once the line has CJK text, not at a space between two Latin words: a name goes to the next
  line whole, and is split at its space only when nothing earlier on the line can break;
- text without CJK characters wraps exactly as before (a unit test compares it with the game's
  algorithm). Korean keeps wrapping at spaces.

It applies to every `Font.split` while the mod is enabled (quest text, tooltips, other mods);
GuideME lays out its own text with `java.text.BreakIterator` and is not affected. Checked with
`-Pdevtest.script=wrap` through the game's font.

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
- A changed setting stops an engine it no longer uses at once (`TranslatorService.releaseUnused`),
  also in the middle of a download, which goes on from there if the setting is changed back.
- Changing the setting resets every object to `DEFAULT` and clears the FTB cached text
  (`clearCachedData()` on the quest file) so the book redraws.
- When a result arrives, on the main thread (at most once per tick): `clearCachedData()` on the
  quest, then `refreshViewQuestPanel()` / `refreshQuestPanel()`, each only when what it shows
  changed: refreshing the viewed quest scrolls it back to its top, which a batch on other quests
  must not do to someone reading.
- While no book is open (`showProgress`, default on): a running chapter, guide or book batch and
  the engine's download are shown at the top left of the game screen (`RenderGuiEvent`), and their
  end or failure as a toast. Hidden with F1 and F3. Changing only this setting does not reset what
  runs (`TranslateConfig.translatingChanged`).
- A newer version (`updateNotice`, default on): the loader's own update check (`updateJSONURL`)
  reads `update.json` from the main branch at startup; `UpdateNotice` says what it found in the
  chat, in English, with a link to the releases, once per game start and 5 s after joining a world.
  `gradlew check` fails unless `update.json` names `mod_version`, and as players are told once it
  is on main, the release follows the merge at once. Versions up to 0.4.1 do not look.
- Small overlay at the bottom of the quest book (z 2500, above FTB's 2000 + tooltips): "翻訳中
  3/12", notices ("open a quest first", "edit mode"). On the first failure of a quest the rest of
  its queued lines are cancelled.
- Errors say what to do, not only what happened: core sorts failures into `engine/Problem` (disk
  full, download, blocked by the system, out of memory as read from llama-server's log, own server
  not reachable, ...), each with its message `questquill.problem.<name>`; the exception's own
  message only goes to the log, or on screen for `OTHER`. An error stays for 30 s from when it is
  first drawn (it may come while the book is closed) or until the next try.
- Lines the model could not translate are counted: "finished ... (3 lines stay in the original)"
  after `Shift+G`, and a notice after `G`.
- G on a quest the server could not translate retries the missing lines.
- Overrides (Phase 4): `config/questquill/overrides/<locale>.snbt`, in FTB Quests' own lang
  format, so entries can be copied from `config/ftbquests/quests/lang/en_us.snbt` and translated.
  A `README.txt` in that folder explains it. Precedence per field: **override > the pack's own
  translation > machine translation**; `ORIGINAL` still shows the source. An overridden field
  counts as official (never sent to the model). Re-read when its modification time changes,
  checked each time the quest book opens; a parse error is shown in red and the file is ignored.

## Translation language independent of the game language (Phases 2 and 4)

Use case: play in English, with English item names (matching JEI and guides), but read quest
text in Japanese. Two settings:

| setting | values | default |
|---|---|---|
| `targetLanguage` | `auto` (= game language) or a Minecraft locale such as `ja_jp` | `auto` |
| `translateItemNames` | `ON` (official names in the target language), `OFF` (names as in the quest text) or `AUTO` | `AUTO` |
| `translateModNames` | `true` (mod names left to the model) or `false` (kept as written) | `false` |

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

**`translateItemNames` (Phase 4: done).** On/off/auto:
- `AUTO` (default): `OFF` while the game language is the quest source language (the game, JEI and
  tooltips show those names, so the quest's own names match them), else `ON`.
- `ON`: names become the target language's official names from the mods' own
  language files (`en_us` → target-locale glossary): `Furnace` → かまど.
- `OFF`: names stay exactly as written in the quest text (identity glossary,
  `GlossaryIndex.buildIdentity`, from the source-language files alone, untranslated and ASCII
  names allowed), e.g. English names matching JEI while the game runs in English.
- Either way the name is **put in by the mod, not by the model** (`markup/NameGuard`): every
  capitalised mention of a glossary name is wrapped in one more numbered tag
  (`<4>Bronze Furnace</4>`), so the model still sees the name, and whatever it writes inside is
  replaced by the official name or the original text. Strict on the first try (every name tag
  back), lenient on the retry; if that fails, once more without name tags but with the line's own
  styling, and only then the stripped fallback. Lower-case mentions ("smelt it in a furnace") are
  ordinary words left to the model.
- Mod names (`Modern Industrialization`, from the loaded mods' display names) are kept as they
  are in both modes: they have no official translation (2B wrote 現代の工業化 and 近代工業化).
  `translateModNames = true` (default `false`) leaves them to the model instead (not added to the
  glossary; `|modNames` in the cache fingerprint).
- Coloured names. Quests usually colour item names (`The &aFurnace&r is ...`). A coloured run that
  is exactly a glossary name (`GlossaryIndex.whole`) is always a name, even where the word rules
  would not trust it; a sentence-initial `The`/`A`/`Your` no longer counts as part of a longer
  name. Such a run's own tag is the name tag: nothing is nested in it, since the model tends to
  drop an inner tag there (and then wrote 炉); spaces or punctuation around the name inside the
  run (`&3Distillery:&r`) stay. A line in one colour counts as one run. With `false`, a coloured
  run of two or more capitalised words is kept even when no mod file names it
  (`&aCreosote Coated Charcoal Block&r`, `Storage Bus`), if its last word ends some known name
  (`Block`, `Bus`): emphasis such as `&cRead This First&r` is translated. Every found name is
  guarded; the prompt lists at most `glossaryLimit` of them. Measured on 46 Continuum quests with coloured names (2B): `The &aFurnace&r` →
  `&aかまど&r` (was `&a炉&r`); with `false` 146 of 159 coloured capitalised runs stay verbatim
  (was 120; the rest are single concept words such as `Metallurgy`), all lines first try.
- Why: the glossary alone is only a hint. Measured on the Phase 0 sample (103 lines naming 149
  English names, counting lower-case mentions too), 2B kept 90.6% with the hint (0.8B 85.2%, 8B
  89.3%), and the misses included real names (`Replica Ingots`); the player saw "Furnace" as 炉.
  With `NameGuard` every protected (capitalised) name comes out exactly; the remaining misses are
  lower-case generic mentions and one loose match (`the end stone` → `The End`). All 199 lines
  still came through on the first try with their styling (2B and 0.8B).
- `keepNames` is in the cache fingerprint (`|keepNames`), and `PROMPT_VERSION` is 3 (2: `NameGuard`,
  3: coloured names), so translations made before are not shown.
- Known loose match: a capitalised verb that is also a block name ("&3Water the vicinity&r")
  is protected as the name.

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
  Agreeing writes `download-consent.txt` in the instance's `questquill/`: asked once per instance. Nothing
  is asked when the files are already there.
- `llama-server -m … --host 127.0.0.1 --port <free> -c <2048 × slots> --parallel <slots>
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
- Server output: `<game dir>/logs/questquill-llama-server.log` (per instance).
- Verified in game (`runDevtest`, label `managed`): consent screen → 30 MB runtime download → 2B
  model adopted by hashing → start → translations, ~8 s from `G` to the first text on an RTX
  4070 Ti SUPER; second launch starts without any prompt. `ManagedServerIT`: idle stop after 4 s,
  restart on demand, close stops the server, an orphaned server of a "crashed game" is stopped.

## Phases

0. **done** ([PHASE0.md](PHASE0.md), `bench/`). Open: VRAM next to a running game (needs the
   player).
1. **core** — done. `gradlew :core:test` (156 tests, plus opt-in corpus and real-server tests). With
   `-Pftbq.lang=<en_us.snbt>` it also round-trips a whole modpack (Continuum 2: 4,596 lines, all
   rendering identically; 4,268 of 4,270 legacy lines byte-identical). Checked end to end against
   PLaMo 3 2B on the whole pack in Phase 0: 4,281 of 4,282 lines translated with tags intact.
2. **Minecraft side** — done. External server (llama-server or OpenAI-compatible, URL in
   `config/questquill-client.toml`), `G` for one quest, `targetLanguage`, `autoShowCached`,
   NeoForge's generic config screen. Checked in game with `gradlew :neoforge-1.21.1:runDevtest`
   (see "In-game check" below) against PLaMo 3 2B: English game + `ja_jp` target, Japanese game,
   a partial official `ja_jp`, `autoShowCached` off, and a stopped server.
3. **Managed server** — done. Pinned llama.cpp + model download with consent, resume and SHA-256
   checks, start on first `G`, warm-up, idle stop, crash cleanup, progress overlay.
4. **Glossary, chapters, overrides** — done. Name glossary from the loaded language files
   (`translateItemNames`, names restored by `NameGuard`), `Shift+G` (chapter, cancellable), `Ctrl+G` (re-translate),
   `config/questquill/overrides/<locale>.snbt`. Config screen (`QuillConfigScreen`, NeoForge's
   with choices where a value has a fixed set): the target language is a list of the game's
   languages PLaMo supports, by name (`LanguagePickScreen`, "same as the game" first); model size,
   GPU use (all / some layers / CPU only) and every enum are buttons with readable names; the
   file keeps the same values (`ja_jp`, `2b`, `99`). Checked with `-Pdevtest.script=config`.
   Checked in game (`-Pdevtest.script=p4`): override shown, `Ctrl+G` re-sends, `Shift+G` on a
   7-quest chapter translated all 7, again sent nothing, `Shift+G` twice on a 145-quest chapter
   stopped it (12/145 done); English game + `ja_jp` target kept "Fusion Reactor", "Plasma
   Turbine", "IV Energy Input Hatch" in English inside the Japanese text.
5. GuideME guides — done (see "Guide books"); FTB Quests and GuideME both optional.
6. Ports to other Minecraft versions / mod loaders. First Forge 1.20.1 (see "Port: Forge 1.20.1").
   Step 1 done: core compiled for Java 17; `TranslatorService`, `Overrides`, `Langs` and the
   glossary cache moved into core (`core/service`), so a port only adds the game side.
   Step 2 done: `forge-1.20.1` translates quests (G, Shift+G, Ctrl+G, overrides, lang-key text).
   Step 3 done: its own settings screen, GuideME 20.1 guides, Japanese/Chinese line wrap.
   Step 4 done: checked in a real Forge install with a whole pack; released in 0.3.0.

## Port: Forge 1.20.1

Most large FTB packs are on Forge 1.20.1, which runs on Java 17. Test pack: Project Infinity
(Forge 47.4, FTB Quests 2001.4.22, GuideME 20.1.15, AE2 15.4 whose guide is a GuideME guide).

- **Module** `forge-1.20.1` next to `neoforge-1.21.1`. core is shared as is. The game side is
  copied and adapted rather than shared: the two versions differ in many small APIs. Same
  storage, keys, config file keys, overrides format and lang files. One release, one jar per port.
- **Build**: ModDevGradle's legacy Forge plugin, Java 17, mixin refmap (1.20.1 runs on SRG names).
- **Events**: mostly one to one (`ScreenEvent`, `RegisterKeyMappingsEvent`, ...), the client tick is
  `TickEvent.ClientTickEvent` (phase END). Config: `ForgeConfigSpec` with the same keys.
- **Gson**: core compiles against Gson 2.10, the one Minecraft 1.20.1 ships (1.21.1 ships 2.10.1;
  `JsonObject.isEmpty()` is 2.10.1 only and crashed 1.20.1).
- **Jar**: `reobfJar` renames calls to SRG names; the manifest's `MixinConfigs` is how Forge 1.20.1
  finds the mixins in production (dev runs pass `--mixin.config`). A `pack.mcmeta` is needed for the
  mod's lang files to load.
- **Quest text**: FTB Quests 2001.x has no translation tables. Text sits in the quest objects
  (`rawTitle`, `rawSubtitle`, `rawDescription`, the chapter's `rawSubtitle`) and is parsed by
  `TextUtils.parseRawText` into cached components. The hook replaces the raw string right before
  it is parsed, at four places: `QuestObjectBase.getTitle`, `Quest.getSubtitle`,
  `Quest.getDescription`, and the chapter button's subtitle. Display only (never in edit mode),
  as on 1.21.1. After new translations the cached components are cleared (`clearCachedData`).
  The quest panel cuts the description into pages from the raw lines (`buildDescriptionIndex`)
  and shows the parsed ones: both read the same lines from the hook, so pages match also when an
  override has more or fewer lines. The selected chapter has no getter (`QuestScreenAccessor`).
- **Source language**: FTB Quests 2001.x does not record it; the text is taken as `en_us`.
- **Lang-key text**: many 1.20.1 packs write only a key (`{ftbquests.chapter.x.quest1.title}`)
  and keep the text in resource-pack lang files (Project Infinity: all of it). core keeps
  `{...}` as an untranslated atom, so the port expands a line that is exactly one key first: if
  the target language's files have the key, that is the pack's own translation (shown, never
  machine translated); else the source language's text is translated. This is per line, so a
  description the pack translated in part gets the rest machine translated. Lang files are read
  through the resource manager, as `GlossaryLoader` does, off the main thread (`QuestLang`); the
  keys wait for them once (`questquill.msg.loading_lang`).
- **Overrides**: keyed like 1.21.1 (`quest.<id>.quest_desc`, ...), so a file works on both.
- **Settings screen**: Forge 1.20.1 has no generic config screen; the port has its own
  (`QuillConfigScreen`, opened from the mod list): a first screen with a button per section of the
  file and "delete all", and a screen per section with the same choices as on 1.21.1 (language
  list, model size, GPU layers, enum names from the lang file), on/off buttons, and text boxes for
  numbers (red and not kept while out of range) and addresses. Like the game's options, a section
  keeps its changes when it closes: the file is saved and the mod applies them itself, since
  Forge does not reload a file the game wrote.
- **GuideME 20.1**: the same internal classes (`MutableGuide`, `ParsedGuidePage`,
  `PageCompiler`), so the guide support carries over; only `FrontmatterNavigation` differs (an
  item NBT tag where 21.1 has components and a depth). Data-driven guides (`guideme_guides`) work,
  so the devtest guide is the same.
- **Line wrap**: the same `LineBreakFinder` mixin. It targets Minecraft, so it is the one mixin
  that needs the refmap; the annotation processor warns that it cannot find the synthetic
  `this$0`, but maps it anyway (the release jar names it `f_92460_`).
- **Not in this port**: Patchouli; NeoForge 1.20.1 (should run the Forge jar, not checked).
- **In-game check**: `gradlew :forge-1.20.1:runDevtest`, same properties and scripts as 1.21.1.
  1.20.1 shows an accessibility screen on first launch: put
  `onboardAccessibility:false` in the run's `options.txt`. `config` expects a Japanese game and
  deletes the saved translations: run it in its own folder and home
  (`-Pdevtest.dir=run/devtest-ui -Pdevtest.home=run/devtest-ui-home`). `quests` expects quests
  not translated yet: after `p4` (which writes an override) its first quest fails. Checked with Project Infinity's quests
  (`config/ftbquests/quests`, its `kubejs/assets/ftbquestlocalizer/lang` as a resource pack,
  `targetLanguage = "ja_jp"`, English game) and BMC4's leftover plain-text quests
  (`-Pdevtest.dir=run/devtest-bmc`): G, second G, override, Ctrl+G, Shift+G, Shift+G stop all PASS;
  `config`, `wrap` and `guide` PASS as on 1.21.1; the game starts without FTB Quests, without
  GuideME, and without both.
- **Steps**: (1) prepare core (done); (2) module, startup, keys, config file, managed server,
  overlay, quest translation (done); (3) settings screen, GuideME, line wrap (done);
  (4) whole-pack check in a real Forge install, release (done, 0.3.0).
- **Real-install check**: the release jar plus the check scripts as a jar of their own
  (`gradlew :forge-1.20.1:reobfDevtestJar`, `build/devtest/`; a `GAMELIBRARY`, not a mod, so it
  only adds classes, and only with `-Dquestquill.devtest=true`), in a Forge installed by the
  official installer (`--installClient` into a folder of its own) and started like a launcher
  (offline). With Project Infinity's 371 mods copied in (Forge 47.4.29, English game,
  `targetLanguage = "ja_jp"`, `QUESTQUILL_HOME` set so no files outside the folder are touched):
  `wrap`, `config`, `p4`, `guide` on AE2's guide (start page, then `-Pdevtest.page`-style one more
  page) PASS; `quests` PASS except one title that is itself an item name ("ME interfaces"): with all
  mods loaded the glossary has it (~30,000 names), so with the game in English it is kept as
  written, which is right. Translating item names (`ON`) gives the pack's Japanese names.

## In-game check (development)

`gradlew :neoforge-1.21.1:runDevtest` starts a dev client with `-Dquestquill.devtest=true`
(`src/devtest`, not in the release jar). It creates a flat creative world, and for each test quest
opens it, takes a screenshot, presses `G` through the real keyboard handler, waits for the
translation, screenshots again, presses `G` again, and writes what the book shows to
`run/devtest/devtest/<label>-report.txt`. Then it quits.

- Quest data: copy a pack's `config/ftbquests/quests` to `neoforge-1.21.1/run/devtest/config/ftbquests/`.
  Tasks that need the pack's other mods can crash the dev server (fluid tasks did); strip them
  from the copy.
- `options.txt` (`lang:`), `config/questquill-client.toml` in `run/devtest` select the case.
- Properties: `-Pdevtest.quests=<hex ids>`, `-Pdevtest.count=3`, `-Pdevtest.label=<name>`,
  `-Pdevtest.script=quests|p4|again|book|download|pack|update|config|guide|wrap` (`wrap`: Japanese text with English names through
  `Font.split` at many widths, at the title screen; `p4`: writes an override for the first quest, then
  `Ctrl+G`, `Shift+G` on the smallest chapter, again, and `Shift+G` start/stop on the biggest;
  `again`: `Ctrl+G` twice must change the text, then a server that is not there must be explained;
  give it a quest the pack has no translation for;
  `pack`: a quest the pack translated, with zero width spaces in the text: none may be shown, and
  `ORIGINAL` still shows the source;
  `update`: the chat message about a newer version, and none while the setting is off
  (`-Pupdate_json_url=http://127.0.0.1:<port>/update.json`, a file that names 9.9.9);
  `book`: the remaining chapters: asked, started, read and closed meanwhile, stopped, shown with
  another model chosen, two chapters to the end, edit mode in the middle, and the mod turned off;
  `download`: the engine's download with the book closed (`-Pdevtest.home` without a runtime);
  `guide`: `G`, `G`, `Shift+G` in a guide, `-Pdevtest.guide=<id>` (default the test guide
  `questquill:devtest`), with `-Pdevtest.page=<page id>` one more page instead of `Shift+G`, for
  big guides; PASS/FAIL lines in the report),
  `-Pdevtest.without=ftbquests,guideme` (leave book mods out; without FTB Quests only startup and
  the settings screen are checked),
  `-Pdevtest.ftbquests=<version>`, `ftblibrary`, `guideme` (run another version of the book mods),
  `-Pdevtest.home=<dir>` (cache, runtime and models, default `run/devtest-home`).
- `MANAGED` mode (default) installs into `run/devtest-home`: the first run shows the consent screen
  (the test accepts it) and downloads. Hard-link an existing model into
  `run/devtest-home/models/` to skip the 1.8 GB download (it is then only hashed). `EXTERNAL`
  mode needs a server at `serverUrl`.
- Mod names in the dev client: only vanilla and FTB are loaded, so to see pack names in the
  glossary put the mods' `en_us.json` (and target-language files) in a resource pack under
  `run/devtest/resourcepacks/` and enable it in `options.txt`.

