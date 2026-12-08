// Android port: an AudioUnit output unit on AAudio (dm/android/compat/include/AudioToolbox/AudioToolbox.h).
// The stream asks for low latency and the unit's own format (interleaved 16-bit or float PCM at its rate and channel count); AAudio's data callback
// calls the unit's render callback with one AudioBuffer over AAudio's buffer, so the host's pull code (hle_audio.c pull_device) is unchanged.
// A stream that disconnects (headphones unplugged, another app taking exclusive audio) stops calling back; the host's watchdog then retries the start,
// which opens a new stream.
#include <AudioToolbox/AudioToolbox.h>
#include <aaudio/AAudio.h>
#include <android/log.h>
#include <pthread.h>
#include <sched.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include "audio_route_policy.h"

// AAudio's Binder/AIDL setup must not run on a small guest thread stack. FIFA 21's audio submit thread overflowed into its guard page in
// libaudioclient_aidl_conversion on Android 17. Use the same per-thread big-stack entry as GL; callbacks still use AAudio's own threads.
OSStatus dm_aaudio_big(OSStatus (*fn)(AudioUnit), AudioUnit u);
__asm__(".text\n.p2align 2\n.globl dm_aaudio_big\n.hidden dm_aaudio_big\ndm_aaudio_big:\n    mov x16, x0\n    mov x0, x1\n    b dm_bigstack_enter\n");

struct dm_audio_component { int unused; };
struct dm_audio_unit {
    AudioStreamBasicDescription fmt; int have_fmt;
    AURenderCallbackStruct cb;
    int32_t frames_hint;
    AAudioStream *st;
    int32_t requested_device;
    _Atomic uint64_t sample_time;
    uint64_t stop_time;    // sample_time at the unit's last stop: unchanged at the next start = the stream stopped calling back (a stall), so it is opened again
    _Atomic int failed;    // the error callback came (disconnected): the next start opens a new stream
    _Atomic int held, in_cb;   // held: stopped, the stream calls back with silence and never into the host (AudioOutputUnitStop); in_cb: data callbacks running
    uint64_t held_frames;  // silence played since the stop: past HOLD_MAX the stream stops itself
    int no_low_latency;    // previous LOW_LATENCY (MMAP) stream never called back: fall back to PERFORMANCE_MODE_NONE (AudioFlinger mixer)
    // Paced ring buffer for bursty AudioFlinger streams (PERFORMANCE_MODE_NONE / Bluetooth, where framesPerBurst > callback frames):
    // AudioFlinger fires 4+ callbacks back-to-back in <0.1 ms every 20 ms, which starves games that queue only 1-2 blocks on AudioOut.
    // Decoupling via a steady 5 ms pacing thread keeps guest callbacks evenly spaced while absorbing AudioFlinger bursts.
    int paced, pace_started;
    int32_t pace_frames, pace_burst;
    uint32_t ring_cap, ring_mask, ring_target, ring_max;
    uint8_t *ring, *pace_buf;
    _Atomic uint64_t ring_w, ring_r;
    _Atomic int pace_run;
    pthread_t pace_th;
};
static struct dm_audio_component g_output;
static _Atomic int32_t g_output_device;
void dm_aaudio_set_device(int32_t id) { atomic_store(&g_output_device, id); }
int32_t dm_aaudio_get_device(void) { return atomic_load(&g_output_device); }
int dm_aaudio_route_stale(AudioUnit u) { return u && u->requested_device != atomic_load(&g_output_device); }

AudioComponent AudioComponentFindNext(AudioComponent after, const AudioComponentDescription *d) {
    return !after && d && d->componentType == kAudioUnitType_Output ? &g_output : NULL;
}
OSStatus AudioComponentInstanceNew(AudioComponent c, AudioComponentInstance *out) {
    if (c != &g_output) return kAudio_UnimplementedError;
    *out = calloc(1, sizeof **out); return *out ? noErr : -1;
}
OSStatus AudioUnitSetProperty(AudioUnit u, AudioUnitPropertyID id, AudioUnitScope scope, AudioUnitElement el, const void *data, UInt32 size) {
    (void)scope; (void)el;
    switch (id) {
    case kAudioUnitProperty_StreamFormat:
        if (size < sizeof u->fmt) return -50;
        memcpy(&u->fmt, data, sizeof u->fmt);
        if (u->fmt.mFormatID != kAudioFormatLinearPCM || (u->fmt.mFormatFlags & kAudioFormatFlagIsNonInterleaved)) return kAudioUnitErr_FormatNotSupported;
        if (!(u->fmt.mFormatFlags & kAudioFormatFlagIsFloat) && u->fmt.mBitsPerChannel != 16) return kAudioUnitErr_FormatNotSupported;
        u->have_fmt = 1; return noErr;
    case kAudioUnitProperty_SetRenderCallback: if (size < sizeof u->cb) return -50; memcpy(&u->cb, data, sizeof u->cb); return noErr;
    case kAudioDevicePropertyBufferFrameSize: if (size >= 4) u->frames_hint = (int32_t)*(const UInt32 *)data; return noErr;
    default: return noErr;
    }
}
OSStatus AudioUnitInitialize(AudioUnit u) { return u->have_fmt && u->cb.inputProc ? noErr : -50; }

static uint64_t mono_ns(void) {
    struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t)t.tv_sec * 1000000000ull + (uint64_t)t.tv_nsec;
}
static void sleep_until_ns(uint64_t target_ns) {
    struct timespec ts = {(time_t)(target_ns / 1000000000ull), (long)(target_ns % 1000000000ull)};
    clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &ts, NULL);
}
static void *pace_main(void *ud) {
    AudioUnit u = ud;
    uint32_t bpf = u->fmt.mBytesPerFrame, frames = (uint32_t)u->pace_frames;
    uint64_t period_ns = (uint64_t)frames * 1000000000ull / (uint64_t)u->fmt.mSampleRate;
    uint64_t next_t = mono_ns();
    uint64_t sample_pos = 0;
    while (atomic_load_explicit(&u->pace_run, memory_order_acquire)) {
        if (atomic_load_explicit(&u->held, memory_order_acquire)) {
            next_t = mono_ns() + period_ns;
            sleep_until_ns(next_t);
            continue;
        }
        uint64_t w = atomic_load_explicit(&u->ring_w, memory_order_relaxed);
        uint64_t r = atomic_load_explicit(&u->ring_r, memory_order_acquire);
        uint64_t fill = w - r;
        if (fill < u->ring_max) {
            atomic_fetch_add(&u->in_cb, 1);
            if (!atomic_load_explicit(&u->held, memory_order_acquire)) {
                AudioBufferList bl = {1, {{u->fmt.mChannelsPerFrame, frames * bpf, u->pace_buf}}};
                AudioUnitRenderActionFlags fl = 0;
                AudioTimeStamp ts = {.mSampleTime = (Float64)sample_pos, .mHostTime = mono_ns()};
                sample_pos += frames;
                if (u->cb.inputProc(u->cb.inputProcRefCon, &fl, &ts, 0, frames, &bl))
                    memset(u->pace_buf, 0, (size_t)frames * bpf);
                uint32_t wi = (uint32_t)(w & u->ring_mask);
                uint32_t n1 = u->ring_cap - wi; if (n1 > frames) n1 = frames;
                memcpy(u->ring + (size_t)wi * bpf, u->pace_buf, (size_t)n1 * bpf);
                if (frames > n1) memcpy(u->ring, u->pace_buf + (size_t)n1 * bpf, (size_t)(frames - n1) * bpf);
                atomic_store_explicit(&u->ring_w, w + frames, memory_order_release);
                fill += frames;
            }
            atomic_fetch_sub(&u->in_cb, 1);
        }
        // Gently lock the pacing cadence to AAudio's consumption rate without ever dumping bursts.
        int64_t step = (int64_t)period_ns;
        if (fill < u->ring_target) step -= (int64_t)(period_ns / 5);
        else if (fill > u->ring_target + (uint64_t)u->pace_burst) step += (int64_t)(period_ns / 10);
        next_t += (uint64_t)step;
        uint64_t now = mono_ns();
        if (next_t > now) sleep_until_ns(next_t);
        else if (now - next_t > 100000000ull) next_t = now;
    }
    return NULL;
}

enum { HOLD_MAX_S = 60 };   // a stop longer than this (the app in the background) ends the stream: the next start opens a new one
static aaudio_data_callback_result_t on_data(AAudioStream *st, void *ud, void *audio, int32_t frames) {
    AudioUnit u = ud;
    atomic_fetch_add(&u->in_cb, 1);
    if (atomic_load(&u->held)) {   // stopped: silence, and the host's output (which it may have freed) is not touched
        memset(audio, 0, (size_t)frames * u->fmt.mBytesPerFrame); atomic_fetch_add(&u->sample_time, (uint64_t)frames);
        int end = (u->held_frames += (uint64_t)frames) > (uint64_t)(u->fmt.mSampleRate * HOLD_MAX_S);
        atomic_fetch_sub(&u->in_cb, 1); (void)st; return end ? AAUDIO_CALLBACK_RESULT_STOP : AAUDIO_CALLBACK_RESULT_CONTINUE;
    }
    if (u->paced) {
        uint32_t bpf = u->fmt.mBytesPerFrame;
        atomic_fetch_add(&u->sample_time, (uint64_t)frames);
        uint64_t r = atomic_load_explicit(&u->ring_r, memory_order_relaxed);
        uint64_t w = atomic_load_explicit(&u->ring_w, memory_order_acquire);
        uint64_t avail = w - r;
        uint32_t take = (uint64_t)frames < avail ? (uint32_t)frames : (uint32_t)avail;
        if (take) {
            uint32_t ri = (uint32_t)(r & u->ring_mask);
            uint32_t n1 = u->ring_cap - ri; if (n1 > take) n1 = take;
            memcpy(audio, u->ring + (size_t)ri * bpf, (size_t)n1 * bpf);
            if (take > n1) memcpy((uint8_t *)audio + (size_t)n1 * bpf, u->ring, (size_t)(take - n1) * bpf);
            atomic_store_explicit(&u->ring_r, r + take, memory_order_release);
        }
        if (take < (uint32_t)frames) memset((uint8_t *)audio + (size_t)take * bpf, 0, (size_t)((uint32_t)frames - take) * bpf);
        atomic_fetch_sub(&u->in_cb, 1); (void)st; return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }
    AudioBufferList bl = {1, {{u->fmt.mChannelsPerFrame, (UInt32)frames * u->fmt.mBytesPerFrame, audio}}};
    AudioUnitRenderActionFlags fl = 0;
    AudioTimeStamp ts = {.mSampleTime = (Float64)atomic_fetch_add(&u->sample_time, (uint64_t)frames), .mHostTime = mono_ns()};
    if (u->cb.inputProc(u->cb.inputProcRefCon, &fl, &ts, 0, (UInt32)frames, &bl)) memset(audio, 0, (size_t)frames * u->fmt.mBytesPerFrame);
    atomic_fetch_sub(&u->in_cb, 1); (void)st; return AAUDIO_CALLBACK_RESULT_CONTINUE;
}
static void on_error(AAudioStream *st, void *ud, aaudio_result_t err) {
    (void)st; AudioUnit u = ud; atomic_store(&u->failed, 1);
    if (err == AAUDIO_ERROR_DISCONNECTED && audio_route_fallback(&g_output_device, u->requested_device))
        __android_log_print(ANDROID_LOG_WARN, "dmhost", "AAudio selected device disconnected; falling back to system output");
    __android_log_print(ANDROID_LOG_WARN, "dmhost", "AAudio stream error %d (%s): the host's watchdog restarts it", err, AAudio_convertResultToText(err));
}
// requestStop only asks: the data callback may still be running after it returns, and the host frees the output it pulls from once the unit is stopped
// (hle_audio.c au_close; games close and open outputs when the operation mode changes). So ending a stream (uninitialize, dispose, opening a new one) waits
// until it is stopped, and a stream that does not get there within a second is closed
static void close_stream(AudioUnit u) {
    if (u->st) { AAudioStream_close(u->st); u->st = NULL; }
    if (u->pace_started) { atomic_store_explicit(&u->pace_run, 0, memory_order_release); pthread_join(u->pace_th, NULL); u->pace_started = 0; }
    free(u->ring); u->ring = NULL; free(u->pace_buf); u->pace_buf = NULL; u->paced = 0;
}
static void stop_stream(AudioUnit u) {
    if (!u->st) return;
    aaudio_stream_state_t s = AAUDIO_STREAM_STATE_UNKNOWN;
    if (AAudioStream_requestStop(u->st) == AAUDIO_OK) {
        s = AAudioStream_getState(u->st);
        for (int i = 0; i < 10 && s != AAUDIO_STREAM_STATE_STOPPED && s != AAUDIO_STREAM_STATE_DISCONNECTED && s != AAUDIO_STREAM_STATE_CLOSED; i++)
            if (AAudioStream_waitForStateChange(u->st, s, &s, 100000000) != AAUDIO_OK) break;
    }
    if (s != AAUDIO_STREAM_STATE_STOPPED) close_stream(u);
}

static OSStatus start_unit(AudioUnit u) {
    // A stop and start (the pause menu holds the game, the app goes to the background) go on with the same stream, which played silence meanwhile. Each new
    // stream is a new AudioFlinger track, and on the Legion Y700 the app's first was a fast track (bypassing the output's Dolby DAP effect), the ones after it
    // normal mixer tracks through it: the sound got louder after the pause menu (13 Sentinels, four toggles: track 1536 frames fast, then four of 2886; the
    // game's own samples at -30 dBFS throughout). Nor is the stream stopped and started again: on a Legion Y700 (TB322FC, Android 16) a restarted stream left
    // Unicorn Overlord's CRI output short in every other callback for good (998 underruns of 2000, 25% of the sound zero padding; the same 200 callbacks a
    // second), where a new stream had none. A stream that failed, stopped itself (HOLD_MAX_S), or did not call back since the stop (the watchdog's retry after
    // a stall) is opened again
    if (u->st && u->requested_device == atomic_load(&g_output_device) && !atomic_load(&u->failed) && AAudioStream_getState(u->st) == AAUDIO_STREAM_STATE_STARTED && (!atomic_load(&u->held) || atomic_load(&u->sample_time) != u->stop_time)) {
        atomic_store(&u->held, 0); return noErr; }
    if (u->st && atomic_load(&u->held) && atomic_load(&u->sample_time) == u->stop_time && !u->no_low_latency) {
        u->no_low_latency = 1;
        __android_log_print(ANDROID_LOG_WARN, "dmhost", "AAudio low-latency stream stalled without callbacks; retrying with PERFORMANCE_MODE_NONE");
    }
    stop_stream(u); close_stream(u);
    atomic_store(&u->failed, 0); atomic_store(&u->held, 0);
    AAudioStreamBuilder *b; aaudio_result_t r = AAudio_createStreamBuilder(&b);
    if (r != AAUDIO_OK) return r;
    AAudioStreamBuilder_setDirection(b, AAUDIO_DIRECTION_OUTPUT);
    u->requested_device = atomic_load(&g_output_device);
    AAudioStreamBuilder_setDeviceId(b, u->requested_device);
    AAudioStreamBuilder_setSampleRate(b, (int32_t)u->fmt.mSampleRate);
    AAudioStreamBuilder_setChannelCount(b, (int32_t)u->fmt.mChannelsPerFrame);
    AAudioStreamBuilder_setFormat(b, u->fmt.mFormatFlags & kAudioFormatFlagIsFloat ? AAUDIO_FORMAT_PCM_FLOAT : AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setPerformanceMode(b, u->no_low_latency ? AAUDIO_PERFORMANCE_MODE_NONE : AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSharingMode(b, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setUsage(b, AAUDIO_USAGE_GAME);
    AAudioStreamBuilder_setContentType(b, AAUDIO_CONTENT_TYPE_MUSIC);
    // 5 ms callbacks unless the host asks otherwise, as the iOS front end sets its I/O buffer (docs/agents/03-bringup.md "Crackling on iOS only"): left to itself AAudio
    // on the Legion Y700 called back with 6-960 frames, more than Tales of Eternia Remastered's CRI output keeps queued (about 2 blocks), so 2600 of 2000 callbacks
    // underran and 11% of the sound was zero padding; with 240 frames, 0 underruns
    int32_t cb_frames = u->frames_hint > 0 ? u->frames_hint : (int32_t)(u->fmt.mSampleRate / 200);
    AAudioStreamBuilder_setFramesPerDataCallback(b, cb_frames);
    AAudioStreamBuilder_setDataCallback(b, on_data, u);
    AAudioStreamBuilder_setErrorCallback(b, on_error, u);
    r = AAudioStreamBuilder_openStream(b, &u->st);
    AAudioStreamBuilder_delete(b);
    if (r != AAUDIO_OK) { u->st = NULL; return r; }
    int32_t burst = AAudioStream_getFramesPerBurst(u->st);
    __android_log_print(ANDROID_LOG_INFO, "dmhost", "AAudio requested device %d, opened device %d (burst %d, cb %d)", u->requested_device, AAudioStream_getDeviceId(u->st), burst, cb_frames);
    if (burst > cb_frames && cb_frames > 0) {
        uint32_t target = (uint32_t)(burst + 2 * cb_frames);
        uint32_t max_fill = (uint32_t)(burst * 2 + 2 * cb_frames);
        uint32_t cap = 8192;
        while (cap < max_fill + (uint32_t)cb_frames * 2) cap <<= 1;
        u->ring = calloc(cap, u->fmt.mBytesPerFrame);
        u->pace_buf = calloc((size_t)cb_frames, u->fmt.mBytesPerFrame);
        if (u->ring && u->pace_buf) {
            u->pace_frames = cb_frames; u->pace_burst = burst;
            u->ring_cap = cap; u->ring_mask = cap - 1;
            u->ring_target = target; u->ring_max = max_fill;
            atomic_store(&u->ring_w, 0); atomic_store(&u->ring_r, 0);
            atomic_store(&u->pace_run, 1);
            u->paced = 1;
            if (!pthread_create(&u->pace_th, NULL, pace_main, u)) {
                u->pace_started = 1;
                __android_log_print(ANDROID_LOG_INFO, "dmhost", "AAudio paced ring active: burst=%d cb=%d target=%u max=%u cap=%u", burst, cb_frames, target, max_fill, cap);
            } else {
                u->paced = 0; free(u->ring); u->ring = NULL; free(u->pace_buf); u->pace_buf = NULL;
            }
        } else {
            free(u->ring); u->ring = NULL; free(u->pace_buf); u->pace_buf = NULL;
        }
    }
    // the device's own rate and channel count must be ours: AAudio converts when they differ (it reports the requested format back)
    r = AAudioStream_requestStart(u->st);
    if (r != AAUDIO_OK) { close_stream(u); return r; }
    return noErr;
}
OSStatus AudioOutputUnitStart(AudioUnit u) { return dm_aaudio_big(start_unit, u); }
// A stop holds the stream (silence, see AudioOutputUnitStart): once it returns no callback is inside the host's render callback, and none enters it until
// the next start (held is set before in_cb is read, and each callback counts itself in before it reads held)
OSStatus AudioOutputUnitStop(AudioUnit u) {
    if (!u->st) return noErr;
    u->held_frames = 0; atomic_store(&u->held, 1);
    while (atomic_load(&u->in_cb)) sched_yield();
    u->stop_time = atomic_load(&u->sample_time); return noErr;
}
static OSStatus uninitialize_unit(AudioUnit u) { stop_stream(u); close_stream(u); return noErr; }
static OSStatus dispose_unit(AudioUnit u) { if (u) { stop_stream(u); close_stream(u); free(u); } return noErr; }
OSStatus AudioUnitUninitialize(AudioUnit u) { return dm_aaudio_big(uninitialize_unit, u); }
OSStatus AudioComponentInstanceDispose(AudioComponentInstance u) { return dm_aaudio_big(dispose_unit, u); }
// AudioConverter (AAC → PCM) is on MediaCodec: dm/android/compat/audioconverter_mediacodec.c
