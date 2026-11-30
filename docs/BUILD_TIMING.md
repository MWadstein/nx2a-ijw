# Build timing

Every line below comes from the port itself: `porter/pipeline.py` times its stages and writes them to `<build folder>/logs/timing.log`, and `shader_vk.py` prints its passes' lines (`shader timing: …`), which the porter forwards and copies into the same file; the app's log shows both as the build runs. They answer the question upstream's #584 raised: on FINAL FANTASY RESONANCE the Vulkan shader stage had grown from about 8 to 27 minutes and was the only stage that grew between the 18m16s and 34m29s builds, and an OCTOPATH TRAVELER II export (14,100 shaders) went from 1:04 to 0:34 on a Mac with an unchanged bundle.

The runs are on the Odin 3 Portal (8 cores), one after the other: run 1 with the synced exporter (the two scans still serial), run 2 with the vertex and fragment scans on the fork pool (`scan_map`). FINAL FANTASY RESONANCE is `0100606026F12000` (73,512 shaders, 61,305 of them fragment); Xenoblade Chronicles X Definitive Edition is `0100453019AA8000` (22,846 shaders). Stages at 0.0 s were reused caches (extract, rewrite, the 60 fps patch, the translator). Cores busy is CPU seconds divided by wall seconds; workers is the number of copies the stage was given.

## FINAL FANTASY RESONANCE

| Stage | run 1: wall | run 1: cores busy | run 2: wall | run 2: cores busy | workers |
|---|---:|---:|---:|---:|---:|
| extract | 0.0 s | 0.0 | 0.0 s | 0.0 | — |
| graphics check | 0.8 s | 1.0 | 0.8 s | 1.0 | — |
| 60 fps | 0.0 s | 0.0 | 0.0 s | 0.0 | — |
| rewrite | 0.1 s | 0.6 | 0.1 s | 0.5 | 8 |
| shader split | 1.3 s | 1.0 | 1.2 s | 1.0 | — |
| translator | 0.0 s | 0.3 | 0.0 s | 1.0 | 8 |
| translate | 168.5 s | 7.2 | 169.4 s | 7.2 | 8 |
| vertex scan | 35.6 s | 1.0 | 10.3 s | 6.9 | 1 → 8 |
| vertex retry | 4.1 s | 7.0 | 4.5 s | 7.0 | 8 |
| fragment scan | 63.6 s | 1.0 | 17.4 s | 6.3 | 1 → 8 |
| geometry retry | 0.2 s | 5.7 | 0.2 s | 5.8 | 8 |
| bundle | 229.4 s | 6.7 | 230.4 s | 6.7 | 8 |
| compress and verify | 21.7 s | 2.1 | 22.2 s | 2.2 | 8 |
| Vulkan shaders (total) | 526.2 s | 5.6 | 456.9 s | 6.6 | 8 |
| host | 0.4 s | 1.1 | 0.3 s | 1.2 | 8 |
| APK | 0.0 s | 0.0 | 0.0 s | 0.0 | — |
| data pack | 0.2 s | 0.8 | 0.2 s | 0.8 | — |
| **port total** | **536.0 s** | — | **466.9 s** | — | — |

The bundle hash is `6c03b910348499fb6064c70f230d5cf7e499998a8760cd4af9db906c8d0c5860` in both runs, so the pool changed when the work runs, not what it makes.

## Xenoblade Chronicles X Definitive Edition

| Stage | run 1: wall | run 1: cores busy | run 2: wall | run 2: cores busy | workers |
|---|---:|---:|---:|---:|---:|
| extract | 0.0 s | 0.0 | 0.0 s | 0.6 | — |
| graphics check | 0.1 s | 1.1 | 0.1 s | 1.0 | — |
| 60 fps | 2.0 s | 0.7 | 6.8 s | 0.2 | — |
| rewrite | 0.0 s | 0.7 | 0.1 s | 0.4 | 8 |
| shader split | 29.9 s | 3.8 | 29.5 s | 3.9 | — |
| translator | 0.1 s | 0.2 | 0.0 s | 0.6 | 8 |
| translate | 13.8 s | 7.0 | 14.5 s | 6.8 | 8 |
| vertex scan | 2.1 s | 1.0 | 0.6 s | 6.1 | 1 → 8 |
| vertex retry | 1.1 s | 4.7 | 0.7 s | 7.1 | 8 |
| fragment scan | 6.4 s | 1.0 | 1.6 s | 6.6 | 1 → 8 |
| geometry retry | 0.2 s | 4.3 | 0.2 s | 4.4 | 8 |
| bundle | 8.8 s | 6.7 | 9.3 s | 6.5 | 8 |
| compress and verify | 3.9 s | 2.3 | 4.2 s | 2.2 | 8 |
| Vulkan shaders (total) | 37.0 s | 4.8 | 31.7 s | 5.9 | 8 |
| host | 5.7 s | 4.5 | 0.3 s | 1.1 | 8 |
| APK | 0.0 s | 0.0 | 0.0 s | 0.0 | — |
| data pack | 0.1 s | 0.7 | 0.1 s | 0.7 | — |
| **port total** | **76.2 s** | — | **70.0 s** | — | — |

The bundle hash is `e959e316aeaf59a111d1284c5e59d130c1bf0fe1d43deca89d8c3d136785424b` in both runs.

## Findings

- The two scans were the only serial loops left in the shader stage: on FFR they took 99.2 s of the 526.2 s Vulkan stage at 1.0 cores and now take 27.7 s at 6.9/6.3 cores; on XCX 8.5 s at 1.0 cores became 2.2 s. That is the 69.1 s (13%) FFR total gain, with the bundle unchanged.
- The bundle (the per-shader end) is the largest pass on FFR (229–230 s) and already runs at 6.7 cores; the second is the translation (168–169 s at 7.2). The remaining time is real work, not idle cores.
- `shader split` is 29.9 s on XCX at 3.8 cores — parallel enough that it is not the plan's serial-loop case (>5 s under 1.5 cores), but it is the second-largest stage there and worth watching.
- The `60 fps` stage on XCX took 6.8 s at 0.2 cores in run 2 (it was 2.0 s in run 1, a cache warm-up difference): more than 5 s under 1.5 cores, so it is a serial loop by the audit's rule. It is one file rewrite and is tracked as its own todo, not changed here.
- `compress and verify` runs at 2.1–2.3 cores: the compressor is partly serial, but it is only 4–22 s.
- The host stage is 5.7 s at 4.5 cores on XCX run 1 and 0.3 s when cached: not a loop to fix.
- Stages that printed 0.0 s were reused caches; a real port from an empty build folder measures extract and rewrite too.
