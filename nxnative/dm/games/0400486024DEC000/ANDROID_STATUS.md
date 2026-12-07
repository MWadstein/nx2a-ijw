# The Legend of Zelda: Ocarina of Time (Switch 2, `0400486024DEC000`, v131072) — Android Vulkan Status

**Target tested**: Odin 3 (Adreno 830, 16 GB RAM), SDK `22.2.8` (`Ounce`), Nintendo EPD (`sead`/`agl`/`gsys`/`Phive`), NVN2/Ampere.

## Current State
- **Playable in-game** (Kokiri Forest / Link's house / Deku Tree cave) at ~20 fps (`~50 ms` frame time, `~38–40 ms` GPU, `~12 ms` CPU replay, ~900 MB system RAM available with `DM_VK_BDA_TOUCH=1`, `DM_VK_BDA_MAX_MB=256`).
- Outdoor lighting and tone mapping match the Switch 2 reference much more closely (no longer blown out), movies and NDSR upscaling bypass cleanly, and steady-state `WaitEvent` timeouts are resolved.

## Completed & Verified Fixes
1. **NVN2 / Ampere Mesh & Task Shaders (`VK_EXT_mesh_shader`)**:
   - Enabled `VK_EXT_mesh_shader` device/pipeline support, mesh/task shader stages (`S.sh[6]`/`S.sh[7]`), and direct + indirect `vkCmdDrawMeshTasksEXT` / `vkCmdDrawMeshTasksIndirectEXT` replay.
   - Fixed GPU hang on indirect mesh draws by copying only the 4-byte NVN task count into a 12-byte `{count, 1, 1}` scratch indirect record.
2. **NDSR & NDVE Bypass (`gfx_vk_exec_xfb.inc`, `ndsr_sq.comp`)**:
   - Replaced heavy Switch 2 HMMA tensor-core upscaling (`agl_ndsr`) and movie U-Net (`nn::ndve`) dispatches with fast linear blits and a `sqrt -> linear` compute shader (`ndsr_sq.comp`), eliminating Turnip compiler crashes and ~30–40 ms/frame compute overhead.
3. **Swapchain sRGB Format Fix (`gfx_vk_present.c`)**:
   - Fixed `present_one` leaving `im_meta_srgb == 0` (`VK_FORMAT_UNDEFINED`) when `present_thread()` didn't pass an explicit format, eliminating `[RED] [vk] the surface offers no format 0 for the window texture` and preventing unintended UNORM/sRGB swapchain mismatch.
4. **Full-Screen White Blowout, Foliage Vanishing, Blue Ground Patch & Shader-Compile Flash**:
   - Resolved full-screen white blowout, foliage disappearing on sword attack, blue ground patch (`tex_flush_upload`/`tex_dirty_upload` + CPU texture first-use), and steady-state `WaitEvent` timeouts.
5. **Lazy BDA Pool Infrastructure (`gfx_vk_core.c`, `hle_nvn.c`, `hle_hid.c`)**:
   - Added `DM_VK_BDA_TOUCH`, `DM_VK_BDA_MAX_MB` (live re-scan), and `DM_CTL pooltouch` diagnostic command to back lazy zero-copy pools referenced by GPU buffer device addresses (`DMSH_GMEM_MAP`).
6. **Switch 2 SDK 22.2.8 HLE & NSO Tooling**:
   - Added `Ounce` HLE stubs (`hle_audio.c`, `hle_codec_video.c`, `hle_hid.c`, `hle_nvn.c`, `hle_offline.c`, `hle_sdk16.c`, `hle_socket.c`, `hle_thread.c`, `hle_time.c`) and NSO/patcher/shader-splitter updates.

## Remaining Issues & Root-Cause Findings
1. **Character Hair Flickering (Active)**:
   - Link's hair flickers in gameplay (`pass 26`, `1440x810`, `fmt 122`, FS `3687985571c47db6`).
   - *Note*: Do **not** enable all 5 cache-bypass toggles (`NOSHC`, `NOSETC`, `NODRVC`, `NOKEEP`, `NOSETMEMO`) simultaneously on 16 GB devices — disabling descriptor/shadow reuse across ~1,410 draws/frame spikes allocations and triggers `lmkd` (`SIGKILL`). Bisect one lightweight toggle at a time (`DM_VK_X_NOKEEP=1`, `DM_VK_X_NOSETMEMO=1`, `DM_VK_X_LANDCUT=1`) or trace `pass 26` directly (`DM_VK_TRACE_PASS=26`).
2. **Missing Cave Moss / Bushes & Rock Grass vs. 16 GB RAM OOM Budget**:
   - **Root cause proven**: Grass blades, rock moss tufts, and cave bushes live in lazy BDA pools (`0x5febb40000 +201.9 MB` for outdoor rock grass/moss; 736 smaller pools totaling `+28.1 MB` for cave moss and bushes).
   - Backing all lazy BDA pools eagerly (`DM_VK_BDA_TOUCH=7`, `DM_VK_BDA_MAX_MB=1024`) restores all foliage immediately, but pins 3,241 pools (`840.4 MB`) at load time and causes `lmkd` to OOM-kill during the ~114 s texture-upload spike (`images: 423 -> 1600`).
   - Safe default (`DM_VK_BDA_TOUCH=1`, `DM_VK_BDA_MAX_MB=256`) loads cleanly with ~900 MB free.
   - **Next step**: Implement surgical on-demand BDA pool backing (only back lazy pools actually missed/referenced by BDA compute/mesh shaders, or defer backing until after the initial texture-upload spike) so foliage renders without pinning 840 MB of unrelated pools.
3. **Dark Cave Walls / Interior Shadows**:
   - Outdoor Great Deku Tree area is properly exposed, while cave walls (`pass 27`) remain too dark (`0.0040` linear vs. Switch 2 reference) and shadows are very dark.
   - **Clues to investigate**: `pass 20` (`360x202 RG16F`) and `pass_08` (`360x202 fmt 37`, bound as `binding 7` in `pass 26`) are currently all zeros; `128x128` cubemap (`5fbfdfd060+0`) and `512x512` 3D GI volume (`5fc40f8060+0`, `A2B10G10R10_UNORM`) are populated; `pass 64` (`99d1ecbf2947464b`) applies `pow(abs(scene), 1.5) + bloom * fp_c3[3].z` + ACES Filmic. Next step is tracing `pass 27` FS and whatever populates `pass 20` / `0x298ce00`.

## Deferred Future Work
- Compute-emulation fallback for NVN2 task/mesh shaders inside `nxnative` for Android drivers lacking `VK_EXT_mesh_shader`.
- Rebuild `dmsh_xlate.dll` and release APK after additional Switch 2 titles are tested.
