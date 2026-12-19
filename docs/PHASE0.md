# Phase 0: measurements

Run on 2026-12-19, RTX 4070 Ti SUPER 16 GB (driver 617.14), llama.cpp `b13513`, PLaMo 3
Translate Q4_K_M GGUFs, FTB Continuum 2 quest text (`en_us.snbt`, 1.21.1, FTB Quests 2101.1.41).
Minecraft was **not** running. Every number comes from the real core pipeline
(`QuestTextTranslator` → `LineTranslator` → llama-server) via `bench/`.

## Model × tag syntax × backend (same 49 quests, 199 lines sent to the model)

| run | tag lines kept | stripped | original | latency per quest (G) median / p90 / max | tok/s gen / prompt | VRAM | load + first request |
|---|---|---|---|---|---|---|---|
| 0.8B `<1>` Vulkan | 99.0% | 1 | 0 | 0.2 s / 0.4 s / 1.0 s | 383 / 1644 | +0.55 GB | 3.0 s + 1.5 s |
| 0.8B `[1]` Vulkan | 96.9% | 3 | 0 | 0.2 s / 0.5 s / 1.1 s | 393 / 1512 | +0.55 GB | 2.5 s + 0.7 s |
| **2B `<1>` Vulkan** | **100%** | **0** | **0** | **0.4 s / 0.7 s / 1.1 s** | 199 / 1038 | **+1.9 GB** | 4.0 s + 0.7 s |
| 2B `[1]` Vulkan | 97.9% | 2 | 0 | 0.4 s / 0.7 s / 1.7 s | 200 / 1087 | +1.9 GB | 3.3 s + 0.7 s |
| 8B `<1>` Vulkan | 99.0% | 1 | 0 | 0.7 s / 1.4 s / 3.3 s | 89 / 628 | +5.2 GB | 5.3 s + 2.0 s |
| 8B `[1]` Vulkan | 99.0% | 1 | 0 | 0.8 s / 1.6 s / 2.8 s | 88 / 655 | +5.2 GB | 4.3 s + 0.8 s |
| 2B `<1>` CUDA 12.4 | 100% | 0 | 0 | 0.3 s / 0.5 s / 0.8 s | 235 / 2915 | +2.1 GB | 2.3 s + 0.0 s |
| 8B `<1>` CUDA 12.4 | 99.0% | 1 | 0 | 0.6 s / 1.2 s / 2.0 s | 98 / 1338 | +5.4 GB | 3.3 s + 0.1 s |
| 2B `<1>` Vulkan, no glossary | 100% | 0 | 0 | 0.3 s / 0.8 s / 1.5 s | 194 / 970 | +1.8 GB | 3.3 s + 0.9 s |

"Tag lines kept" = lines with tags whose tags all came back (first try or retry), out of 98.
"Latency per quest" = all lines of one quest, translated concurrently, as after pressing `G`.
No request hit the token limit; the largest request was 265 tokens.

(These runs predate the bench's retry-attribution fix, so their first-try split is not shown;
kept/stripped/original are exact.)

## Whole modpack, 2B `<1>` Vulkan

1,021 quests, 4,467 translatable lines, 4,282 sent to the model (the rest were identical lines,
answered from the cache), 1,555 lines passed through (blank, images, page breaks).

- 4,281 translated with all tags intact, 1 stripped (5 tags in one long line), 0 left original, 0 errors.
- The whole book: 6.1 minutes. Per quest: median 0.3 s, p90 0.6 s, max 1.9 s.
- Largest request: 378 tokens of context, so `-c 2048` with 2 slots (1,024 each) is ample.
- After hoisting a JSON line's dominant style into an untagged base, all 1,014 lines of the
  208 JSON-containing quests went through on the first try (also run with `-c 2048 --prio -1`:
  same speed).

## Findings and decisions

- **Tag syntax `<1>`.** `[1]` loses 1–2 points on every model size.
- **Default model 2B.** Best tag retention, 0.3–0.4 s per quest, +1.9 GB VRAM. 8B kept no more
  tags in this sample, is about 2x slower and needs +5.2 GB; 0.8B is the low-VRAM option (+0.55 GB).
  Translation quality was spot-checked by reading outputs, not scored.
- **Vulkan by default.** CUDA is faster (prompt ~3x, generation +18%, no first-request shader
  compile) but costs a 760 MB download and only works on NVIDIA. Both are fast enough for one quest.
- **Warm-up.** The first request after start takes 0.7–2 s on Vulkan (shader compile); Phase 3
  sends a tiny request right after `/health`.
- **Raw prompt path verified.** `/completion` adds BOS and parses `<|plamo:*|>` as special tokens;
  `/v1/chat/completions` with the raw prompt as the user message returns identical output.
- **Glossary helps.** It changed 73 of 200 lines, mostly to the mods' official item names
  (e.g. names that matched the mod's `ja_jp` instead of a free translation). One misfire found
  ("Beam" inside "Beam Optics") and fixed: single-word terms next to another capitalised word
  are skipped.
- **2B can still mistranslate** individual words (seen once: "mined" read as a landmine in a
  stripped retry). Overrides (Phase 4) and `Ctrl+G` re-translation cover that.
- **Low process priority** (`--prio -1`) did not slow translation.

## Still open

- VRAM and FPS with Minecraft running (needs the player: start the pack, then run a bench).

## Reproduce

```
gradlew :bench:installDist
bench/build/install/bench/bin/bench run \
  --server <llama.cpp>/llama-server.exe --model plamo-3-translate-2b-Q4_K_M.gguf \
  --lang <instance>/config/ftbquests/quests/lang/en_us.snbt \
  --mods <instance>/mods --mc-assets <launcher>/assets --mc-index 17 --mc-jar <launcher>/versions/1.21.1/1.21.1.jar \
  --out <dir> --label 2b --syntax ANGLE --lines 200 --seed 7   # or --all, --only-json
```

Each run writes `results.jsonl` (every line: source, tagged text, output, outcome),
`samples.md`, `summary.json`, and appends a row to `<dir>/summary.md`. Results contain modpack
text, so they stay out of the repository.
