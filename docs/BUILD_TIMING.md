# Build timing

Every line below comes from the port itself: `porter/pipeline.py` times its stages and writes them to `<build folder>/logs/timing.log`, and `shader_vk.py` prints its passes' lines (`shader timing: …`), which the porter forwards and copies into the same file; the app's log shows both as the build runs. They answer the question upstream's #584 raised: on FINAL FANTASY RESONANCE the Vulkan shader stage had grown from about 8 to 27 minutes and was the only stage that grew between the 18m16s and 34m29s builds, and an OCTOPATH TRAVELER II export (14,100 shaders) went from 1:04 to 0:34 on a Mac with an unchanged bundle.

The runs are on the Odin 3 Portal (8 cores), one after the other: run 1 with the synced exporter (the two scans still serial), run 2 with the vertex and fragment scans on the fork pool (`scan_map`). FINAL FANTASY RESONANCE is `0100606026F12000` (73,512 shaders, 61,305 of them fragment); Xenoblade Chronicles X Definitive Edition is `0100453019AA8000` (22,846 shaders). Stages at 0.0 s were reused caches (extract, rewrite, the 60 fps patch, the translator). Cores busy is CPU seconds divided by wall seconds; workers is the number of copies the stage was given.

**Cores busy is not a serial-loop meter by itself.** It counts CPU seconds, and a stage that waits (a socket, a lock) spends that time at 0.0 cores without being serial: `60 fps` on XCX read 6.8 s at 0.2 cores in run 2 because the FPSLocker-Warehouse fetch was waiting out the app's proxy, not because one core was busy. A low reading means "mostly waiting or one thread", and only the stage's own split says which (see [the 60 fps stage after its fix](#the-60-fps-stage-after-its-fix-2026-11-30)).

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

### The 60 fps stage after its fix (2026-11-30)

The stage was two costs: a byte-by-byte scan of `main` for the FPSLocker config's code cave (`fpsasm.cave`, 1.08 s at this game's 31 MB image) and the warehouse fetch (0.2–0.4 s when the proxy kept the handshake, up to 15 s of 1+2+4+8 s backoff when it did not). The scan now finds zero runs with `bytes.find` (0.043 s on the same image), and the config is fetched on a thread started before extraction and joined at the stage, so the fetch overlaps the 21 s extract.

| Run | wall | cores busy | fetch | joined | convert |
|---|---:|---:|---:|---:|---:|
| run 2 above (before) | 6.8 s | 0.2 | on the stage | — | — |
| clean build (before) | 1.9 s | 0.8 | on the stage | — | — |
| cold build (after) | 0.5 s | 1.0 | 0.2 s in the background | 0.00 s | 0.48 s |
| warm build (after) | 0.7 s | 0.8 | 0.2 s in the background | 0.12 s | 0.52 s |

`timing.log` carries the split as a plain line: `60 fps timing: config fetched in 0.2 s in the background, joined in 0.00 s; convert 0.48 s`. The stage's own log line says whether the config came from the warehouse, a prefetch, or the copy a failed fetch fell back on. `fpslock.tsv`, `patches.py` and the cached YAML were byte-identical to the 2026-11-30 run before the change (`e040a9d6…`, `3cb245dc…`, `26079da6…`), so the speed is all that changed.

## Findings

- The two scans were the only serial loops left in the shader stage: on FFR they took 99.2 s of the 526.2 s Vulkan stage at 1.0 cores and now take 27.7 s at 6.9/6.3 cores; on XCX 8.5 s at 1.0 cores became 2.2 s. That is the 69.1 s (13%) FFR total gain, with the bundle unchanged.
- The bundle (the per-shader end) is the largest pass on FFR (229–230 s) and already runs at 6.7 cores; the second is the translation (168–169 s at 7.2). The remaining time is real work, not idle cores.
- `shader split` is 29.9 s on XCX at 3.8 cores — parallel enough that it is not the plan's serial-loop case (>5 s under 1.5 cores), but it is the second-largest stage there and worth watching.
- The `60 fps` stage on XCX took 6.8 s at 0.2 cores in run 2 (it was 2.0 s in run 1, a cache warm-up difference). That is waiting, not a serial loop: the cave scan and the warehouse fetch, split apart in [the section above](#the-60-fps-stage-after-its-fix-2026-11-30); it is now 0.5–0.7 s at 1.0 cores, with the fetch on a background thread.
- `compress and verify` runs at 2.1–2.3 cores: the compressor is partly serial, but it is only 4–22 s.
- The host stage is 5.7 s at 4.5 cores on XCX run 1 and 0.3 s when cached: not a loop to fix.
- Stages that printed 0.0 s were reused caches; a real port from an empty build folder measures extract and rewrite too.
