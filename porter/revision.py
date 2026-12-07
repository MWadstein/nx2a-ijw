"""APK/player runtime interface revision. Bump only for incompatible interface changes.

2: the host gained the drawer's frame rate step (jni_android.c's perfPinSet/perfPinGet): the app calls them, so a pack's
runtime has to be rebuilt for the step to exist.
3: the host gained the drawer's motion switches (jni_android.c's motionSet/motionGet): the app calls them from the
drawer's Controls tab, so a pack's runtime has to be rebuilt for the motion to exist.
4: the host gained the drawer's audio output and GPU clock switch (jni_android.c's audioSet/audioGet and
gpuTurboSet/gpuTurboGet): the app calls them, so a pack's runtime has to be rebuilt for them to exist.
5: the host gained the gamepad center's table and the release of every key (jni_android.c's padMapping/padReleaseAll):
the app calls them, so a pack's runtime has to be rebuilt for the center to exist.
6: the host gained the Android game mode (jni_android.c's perfGameMode): the app calls it on every resume, so a
pack's runtime has to be rebuilt for the mode to reach the host.
7: the 0.4.0 base's host (the frame-pacing policy module, the driver quirk table, the regional firmware fonts with
the CJK fallback, multiplayer's per-player input routing): no new JNI surface, but every pack's runtime is rebuilt
so its host is this base's — a pack from 0.3.0 keeps its 0.3.0 host otherwise, and none of the new host reaches it.
8: the app pushes the controller's axis roles and the way it reports its face buttons (twelve axes in the motion
event, RX/RY appended; the pad table's dev line carries ztrig/rxstick and coded): the app sends them, so a pack's
runtime has to be rebuilt for the host to read them — the old host takes ten axes and ignores the new rows, and the
roles stay off without a word.
9: the host commits save slots on emulated storage (/sdcard): set_guest_name tolerates ENOTSUP from removexattr and
renamex_np falls back to a three-rename exchange when RENAME_EXCHANGE is unsupported. No new JNI surface, but an
installed player's runtime was compiled before that host fix and keeps failing to write new slots (errno=95, then a
failed commit) until it is rebuilt, so every pack's runtime is rebuilt on the next launch after this update.
10: the host's writable Vulkan caches are keyed on the game build and shader bundle, with a new prewarm record magic:
installed runtimes need rebuilding so their host rejects the old caches instead of reusing stale driver records.
11: a queue keeps the raster origin captured when it was created; installed runtimes need rebuilding for the winding
fix to apply.
12: generic upstream host fixes reached the shared C core: movie inputs sent after EOS are returned without decoding,
NVN host-lent command segments are sized by the request, and the audio update lock is read from UpdateImpl on SDK 19+.
Installed runtimes need rebuilding so these fixes reach games.
13: the Android host exposes recorded-pipeline warm-up progress after replay loads the main module, counts cached,
rejected and async-pending records exactly once, and guards Vulkan/prewarm initialization with pthread_once.
Installed runtimes need rebuilding so the loading overlay and the thread-safe warm-up path reach every game.
14: the sweep of upstream main at 043a781c8 changed the shared host and Vulkan core: the vertex SPIR-V patches, the
texture cache and command-queue fixes, and the HID, Oodle and software-keyboard host fixes. No new JNI surface, but
an installed runtime was built before these, so every pack's runtime is rebuilt on the next launch after this update.
15: the host waits 50 ms before a trigger's own key counts: a controller that reports both its key and its travel no longer
flashes ZL/ZR at the first touch, and the threshold alone owns the press (the app's controller preview waits the same way).
Installed runtimes need rebuilding for the game to behave like the preview.
16: the pad table's dev line carries keylabels (a pad whose key codes follow its printed legend): the app sends it, so a
pack's runtime has to be rebuilt for the host to read the letters the player sees instead of the generic key names.
17: the pad table's dev line carries face/facekey (the four face buttons' codes as the four-point question learned them)
instead of labels/coded/keylabels: a runtime built for 16 ignores the new line and maps the face buttons by position,
which inverts two of them on a pad that reports its printed letters. Installed runtimes need rebuilding.
18: save transaction fixes (per-transaction save state, stale handle rejection, RO save fixes) and the 2026-12-04
upstream-nx2android/main (dd5550ce2) Vulkan/host sync (GS split batching, sync pipeline budget, 2D-in-buffer row-0 views,
DM_DYN_FPS, DM_ADAPT_OPMODE_RESET). Installed runtimes need rebuilding so the updated shared C core reaches every game.
19: opt-in lazy shader overlay (DM_VK_LAZY_SHADERS=1 in gfx_vk_shader.c with 250 ms cooldown retry) and Switch 2 host
updates (dm_sdk_ounce() detection in loader.c, 6-core I_CoreMask in hle_svc.c, switch2_proto.h). Installed runtimes
need rebuilding so the updated shared C core reaches every game.
20: Switch 2 NVN2 DLSS upscaling (SGSR 2.0 temporal / SGSR 1.0 spatial / bilinear) with Quality tab JNI hooks
(dlssModeSet/Get, dlssSharpSet/Get, dlssActive), Switch 2 HardwareOpusDecoderManager HLE (hle_codec.c), and the
general SPIR-V NaN-lerp guard (DM_VK_NAN_LERP). Installed runtimes need rebuilding so these hooks and fixes reach
every game.
"""
PLAYER_API_REVISION = 20

# The game profiles the player imports (a package of nxnative/dm/games/<title ID>/ folders) into their own folder: what the package was cut from.
# PROFILES_REVISION orders the profiles a package holds: it is bumped whenever they change, a sync of upstream's profiles and a fix made here
# alike (1: the first sync, seedds/nxnative at PROFILES_COMMIT; 2: Xenoblade X 1.0.2's malloc cut and camera fix; 3: 2026-12-04 upstream sync
# adding Android profiles for XCX DE, NieR Asia, DQ I & II, Fate/Samurai Remnant, and Yu-Gi-Oh!; 4: Xenoblade Chronicles DE Switch 2 profile
# 0400FF500E34A001). An import never replaces a profile with one of an older revision, so the number has to go up with every change;
# PROFILES_COMMIT is the upstream commit the profiles come from.
PROFILES_REVISION = 4
PROFILES_COMMIT = 'bf1e4edd48b448bbe3f8fadab6a14ff1819ac742'
PROFILES_REPO = 'https://github.com/seedds/nxnative'
