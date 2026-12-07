// nn::codec::HardwareOpusDecoder: the real device decodes in hardware via the hwopus service (the game's audio and cutscene tracks are all Opus; this is not an online feature).
// Host: the constructor instead constructs the SDK's software OpusDecoder in the same memory (the sdk bundles libopus, native ARM).
// Basis: both are implementations of nn::codec::IOpusDecoder, with the 10 vtable slots identical one by one in order and signature (destructor×2, GetWorkBufferSize, IsInitialized,
// Initialize, Finalize, GetSampleRate, GetChannelCount, Reset, DecodeInterleaved); the game allocates 0x40 bytes and the software object is 0x30 bytes.
#include "hle.h"

HLE_FORCE("_ZN2nn5codec19HardwareOpusDecoderC1Ei", "hwopus service; replaced by the SDK software OpusDecoder (same IOpusDecoder virtual interface)",
          void, h_codec_HwOpusCtor, void *self, int option) {
    (void)option;
    static void (*soft_ctor)(void *);
    if (!soft_ctor && !(soft_ctor = guest_sym("_ZN2nn5codec11OpusDecoderC1Ev"))) die("missing the OpusDecoder constructor");
    soft_ctor(self);
}

// The C interface to the same hardware decoder (Tears of the Kingdom, SDK 20.5.22: GetHardwareOpusDecoderWorkBufferSize opens hwopus and aborts in sm::Initialize).
// Each call goes to the sdk's software C interface instead. The software decoder state lives in a host block kept per game decoder object (objmap), so the size of the
// game's HardwareOpusDecoderType does not matter; the game's work buffer is sized by GetOpusDecoderWorkBufferSize and handed to the software decoder as is.
#define SOFT_OPUS_STATE 0x200   // bytes for the software OpusDecoderType (larger than the SDK's)
#define HW_OPUS_MGR_MAGIC 0x4F504D47u   // 'OPMG': decoder initialized via Switch 2 HardwareOpusDecoderManager

typedef struct hw_opus_req {
    int16_t *pcm;
    int samples;
    int channels;
    int state;   // 0 = waiting, 1 = completed
    struct hw_opus_req *next;
} hw_opus_req_t;

typedef struct hw_opus_mgr hw_opus_mgr_t;

typedef struct hw_opus_dec {
    uint8_t soft[SOFT_OPUS_STATE];   // MUST stay first so (void*)dec == software OpusDecoderType*
    uint32_t magic;
    hw_opus_mgr_t *mgr;
    void *mgr_guest;
    void *work_buf;
    int sample_rate;
    int channels;
    int64_t frame_duration_ns;
    hw_opus_req_t *q_head, *q_tail;
    int n_waiting;
    int n_completed;
    struct hw_opus_dec *next_in_mgr;
} hw_opus_dec_t;

struct hw_opus_mgr {
    pthread_mutex_t mu;
    void *event;
    int max_sample_rate;
    int max_channels;
    int64_t max_frame_duration_ns;
    int max_decoders;
    int total_io_buffers;
    int used_io_buffers;
    int used_decoders;
    hw_opus_dec_t *decs;
};

static void hw_opus_dec_clear_queue_locked(hw_opus_dec_t *d) {
    hw_opus_req_t *r = d->q_head;
    while (r) {
        hw_opus_req_t *nx = r->next;
        free(r->pcm);
        free(r);
        r = nx;
    }
    if (d->mgr) {
        int drop = d->n_waiting + d->n_completed;
        d->mgr->used_io_buffers = d->mgr->used_io_buffers > drop ? d->mgr->used_io_buffers - drop : 0;
    }
    d->q_head = d->q_tail = NULL;
    d->n_waiting = d->n_completed = 0;
}

static void *opus_fn(const char *name) { void *f = guest_sym(name); if (!f) die("sdk lacks %s", name); return f; }
static void *opus_soft(const void *hw) { void *s = objmap_get(hw); if (!s) die("Opus decoder %p was not initialized by the host", hw); return s; }
HLE_FORCE("_ZN2nn5codec36GetHardwareOpusDecoderWorkBufferSizeEiii", "hwopus service; work buffer computed for the software decoder", size_t, h_codec_HwOpusWorkSize, int rate, int ch, int option) {
    (void)option; size_t (*f)(int, int) = opus_fn("_ZN2nn5codec28GetOpusDecoderWorkBufferSizeEii"); return f(rate, ch);
}
// SDK 11's form without the option (Big Brain Academy: Brain vs. Brain sizes its decoders with it early in nnMain, main+0x31f8e8; the SDK's own opens hwopus and aborts resolving the service)
HLE_FORCE("_ZN2nn5codec36GetHardwareOpusDecoderWorkBufferSizeEii", "hwopus service; work buffer computed for the software decoder (SDK 11 two-argument version)", size_t, h_codec_HwOpusWorkSize2,
          int rate, int ch) {
    size_t (*f)(int, int) = opus_fn("_ZN2nn5codec28GetOpusDecoderWorkBufferSizeEii"); return f(rate, ch);
}
HLE_FORCE("_ZN2nn5codec29InitializeHardwareOpusDecoderEPNS0_23HardwareOpusDecoderTypeEiiPvmi", "hwopus service; replaced by the software OpusDecoder", int, h_codec_HwOpusInit,
          void *hw, int rate, int ch, void *buf, size_t size, int option) {
    (void)option; int (*f)(void *, int, int, void *, size_t) = opus_fn("_ZN2nn5codec21InitializeOpusDecoderEPNS0_15OpusDecoderTypeEiiPvm");
    hw_opus_dec_t *d = objmap_get(hw); if (!d) { d = calloc(1, sizeof *d); objmap_put(hw, d); }
    return f(d->soft, rate, ch, buf, size);
}
HLE_FORCE("_ZN2nn5codec27FinalizeHardwareOpusDecoderEPNS0_23HardwareOpusDecoderTypeE", "hwopus service; software OpusDecoder", void, h_codec_HwOpusFini, void *hw) {
    void (*f)(void *) = opus_fn("_ZN2nn5codec19FinalizeOpusDecoderEPNS0_15OpusDecoderTypeE");
    hw_opus_dec_t *d = objmap_del(hw);
    if (!d) return;
    if (d->magic == HW_OPUS_MGR_MAGIC) {
        hw_opus_mgr_t *m = d->mgr;
        if (m) {
            pthread_mutex_lock(&m->mu);
            hw_opus_dec_clear_queue_locked(d);
            for (hw_opus_dec_t **pp = &m->decs; *pp; pp = &(*pp)->next_in_mgr) {
                if (*pp == d) { *pp = d->next_in_mgr; break; }
            }
            if (m->used_decoders > 0) m->used_decoders--;
            pthread_mutex_unlock(&m->mu);
        }
        f(d->soft);
        free(d->work_buf);
    } else {
        f(d->soft);
    }
    free(d);
}
HLE_FORCE("_ZN2nn5codec32GetHardwareOpusDecoderSampleRateEPKNS0_23HardwareOpusDecoderTypeE", "hwopus service; software OpusDecoder", int, h_codec_HwOpusRate, const void *hw) {
    int (*f)(const void *) = opus_fn("_ZN2nn5codec24GetOpusDecoderSampleRateEPKNS0_15OpusDecoderTypeE"); return f(opus_soft(hw));
}
HLE_FORCE("_ZN2nn5codec34GetHardwareOpusDecoderChannelCountEPKNS0_23HardwareOpusDecoderTypeE", "hwopus service; software OpusDecoder", int, h_codec_HwOpusCh, const void *hw) {
    int (*f)(const void *) = opus_fn("_ZN2nn5codec26GetOpusDecoderChannelCountEPKNS0_15OpusDecoderTypeE"); return f(opus_soft(hw));
}
HLE_FORCE("_ZN2nn5codec24ResetHardwareOpusDecoderEPNS0_23HardwareOpusDecoderTypeE", "hwopus service; software OpusDecoder", void, h_codec_HwOpusReset, void *hw) {
    void (*f)(void *) = opus_fn("_ZN2nn5codec16ResetOpusDecoderEPNS0_15OpusDecoderTypeE");
    hw_opus_dec_t *d = opus_soft(hw);
    if (d->magic == HW_OPUS_MGR_MAGIC && d->mgr) {
        pthread_mutex_lock(&d->mgr->mu);
        hw_opus_dec_clear_queue_locked(d);
        f(d->soft);
        pthread_mutex_unlock(&d->mgr->mu);
    } else {
        f(d->soft);
    }
}
HLE_FORCE("_ZN2nn5codec33DecodeOpusInterleavedWithHardwareEPNS0_23HardwareOpusDecoderTypeEPmPiPsmPKvm", "hwopus service; software OpusDecoder", int, h_codec_HwOpusDecode,
          void *hw, size_t *consumed, int *samples, int16_t *out, size_t out_size, const void *in, size_t in_size) {
    int (*f)(void *, size_t *, int *, int16_t *, size_t, const void *, size_t) = opus_fn("_ZN2nn5codec21DecodeOpusInterleavedEPNS0_15OpusDecoderTypeEPmPiPsmPKvm");
    return f(opus_soft(hw), consumed, samples, out, out_size, in, in_size);
}

// Switch 2 (SDK 21.4+) HardwareOpusDecoderManager async/batched API (e.g. Xenoblade Chronicles: Definitive Edition – Nintendo Switch 2 Edition):
// The SDK's own implementation connects to the hwopus service and aborts in sm::Initialize. Here each manager-backed decoder wraps the SDK's
// software OpusDecoder; Enqueue decodes into a queued PCM buffer, Execute transitions waiting requests to completed and signals the manager's
// SystemEvent, and Dequeue copies out the decoded PCM.
HLE_FORCE("_ZN2nn5codec43GetHardwareOpusDecoderManagerWorkBufferSizeEiiNS_8TimeSpanEii", "hwopus manager; work buffer sized for host-backed software Opus decoders",
          size_t, h_codec_HwOpusMgrWorkSize, int rate, int ch, int64_t frame_dur, int max_dec, int io_bufs) {
    (void)rate; (void)ch; (void)frame_dur;
    size_t nd = max_dec > 0 ? (size_t)max_dec : 1;
    size_t ni = io_bufs > 0 ? (size_t)io_bufs : 1;
    return ((nd * 0x8000u + ni * 0x2000u + 0xFFFu) & ~(size_t)0xFFFu);
}
HLE_FORCE("_ZN2nn5codec36InitializeHardwareOpusDecoderManagerEPNS0_30HardwareOpusDecoderManagerTypeEPNS_2os15SystemEventTypeEiiNS_8TimeSpanEiiPvm",
          "hwopus manager; backed by host software Opus decoders", int, h_codec_HwOpusMgrInit,
          void *mgr_g, void *ev, int rate, int ch, int64_t frame_dur, int max_dec, int io_bufs, void *work_buf, size_t work_size) {
    (void)work_buf; (void)work_size;
    hw_opus_mgr_t *old = objmap_del(mgr_g);
    if (old) { pthread_mutex_destroy(&old->mu); free(old); }
    hw_opus_mgr_t *m = calloc(1, sizeof *m);
    pthread_mutex_init(&m->mu, NULL);
    m->event = ev;
    m->max_sample_rate = rate;
    m->max_channels = ch;
    m->max_frame_duration_ns = frame_dur;
    m->max_decoders = max_dec > 0 ? max_dec : 16;
    m->total_io_buffers = io_bufs > 0 ? io_bufs : 64;
    if (ev) hle_rebind_system_event(ev, 1);
    objmap_put(mgr_g, m);
    LOG("[codec] InitializeHardwareOpusDecoderManager mgr=%p ev=%p rate=%d ch=%d max_dec=%d io_bufs=%d", mgr_g, ev, rate, ch, max_dec, io_bufs);
    return 0;
}
HLE_FORCE("_ZN2nn5codec34FinalizeHardwareOpusDecoderManagerEPNS0_30HardwareOpusDecoderManagerTypeE", "hwopus manager; finalize",
          void, h_codec_HwOpusMgrFini, void *mgr_g) {
    hw_opus_mgr_t *m = objmap_del(mgr_g);
    if (!m) return;
    pthread_mutex_lock(&m->mu);
    for (hw_opus_dec_t *d = m->decs; d; d = d->next_in_mgr) d->mgr = NULL;
    m->decs = NULL;
    pthread_mutex_unlock(&m->mu);
    pthread_mutex_destroy(&m->mu);
    free(m);
}
HLE_FORCE("_ZN2nn5codec46GetHardwareOpusDecoderManagerFreeIoBufferCountEPKNS0_30HardwareOpusDecoderManagerTypeE", "hwopus manager; free IO buffer count",
          int, h_codec_HwOpusMgrFreeIo, const void *mgr_g) {
    hw_opus_mgr_t *m = objmap_get(mgr_g);
    if (!m) return 0;
    pthread_mutex_lock(&m->mu);
    int v = m->total_io_buffers - m->used_io_buffers;
    pthread_mutex_unlock(&m->mu);
    return v > 0 ? v : 0;
}
HLE_FORCE("_ZN2nn5codec47GetHardwareOpusDecoderManagerTotalIoBufferCountEPKNS0_30HardwareOpusDecoderManagerTypeE", "hwopus manager; total IO buffer count",
          int, h_codec_HwOpusMgrTotalIo, const void *mgr_g) {
    hw_opus_mgr_t *m = objmap_get(mgr_g);
    return m ? m->total_io_buffers : 0;
}
HLE_FORCE("_ZN2nn5codec47GetHardwareOpusDecoderManagerUsingIoBufferCountEPKNS0_30HardwareOpusDecoderManagerTypeE", "hwopus manager; using IO buffer count",
          int, h_codec_HwOpusMgrUsingIo, const void *mgr_g) {
    hw_opus_mgr_t *m = objmap_get(mgr_g);
    if (!m) return 0;
    pthread_mutex_lock(&m->mu);
    int v = m->used_io_buffers;
    pthread_mutex_unlock(&m->mu);
    return v;
}
HLE_FORCE("_ZN2nn5codec53GetHardwareOpusDecoderManagerFreeDecoderResourceCountEPKNS0_30HardwareOpusDecoderManagerTypeE", "hwopus manager; free decoder count",
          int, h_codec_HwOpusMgrFreeDec, const void *mgr_g) {
    hw_opus_mgr_t *m = objmap_get(mgr_g);
    if (!m) return 0;
    pthread_mutex_lock(&m->mu);
    int v = m->max_decoders - m->used_decoders;
    pthread_mutex_unlock(&m->mu);
    return v > 0 ? v : 0;
}
HLE_FORCE("_ZN2nn5codec54GetHardwareOpusDecoderManagerTotalDecoderResourceCountEPKNS0_30HardwareOpusDecoderManagerTypeE", "hwopus manager; total decoder count",
          int, h_codec_HwOpusMgrTotalDec, const void *mgr_g) {
    hw_opus_mgr_t *m = objmap_get(mgr_g);
    return m ? m->max_decoders : 0;
}
HLE_FORCE("_ZN2nn5codec54GetHardwareOpusDecoderManagerUsingDecoderResourceCountEPKNS0_30HardwareOpusDecoderManagerTypeE", "hwopus manager; using decoder count",
          int, h_codec_HwOpusMgrUsingDec, const void *mgr_g) {
    hw_opus_mgr_t *m = objmap_get(mgr_g);
    if (!m) return 0;
    pthread_mutex_lock(&m->mu);
    int v = m->used_decoders;
    pthread_mutex_unlock(&m->mu);
    return v;
}
HLE_FORCE("_ZN2nn5codec49ValidateHardwareOpusDecoderManagerDecoderResourceEPKNS0_30HardwareOpusDecoderManagerTypeEiiNS_8TimeSpanE", "hwopus manager; validate resource",
          int, h_codec_HwOpusMgrValidate, const void *mgr_g, int rate, int ch, int64_t frame_dur) {
    (void)mgr_g; (void)rate; (void)ch; (void)frame_dur;
    return 1;
}
HLE_FORCE("_ZN2nn5codec29InitializeHardwareOpusDecoderEPNS0_23HardwareOpusDecoderTypeEiiNS_8TimeSpanEPNS0_30HardwareOpusDecoderManagerTypeE",
          "hwopus manager; initialize decoder backed by software OpusDecoder", int, h_codec_HwOpusInitMgr,
          void *hw, int rate, int ch, int64_t frame_dur, void *mgr_g) {
    hw_opus_mgr_t *m = objmap_get(mgr_g);
    if (!m) die("HardwareOpusDecoderManager %p was not initialized by the host", mgr_g);
    size_t (*wsz_fn)(int, int) = opus_fn("_ZN2nn5codec28GetOpusDecoderWorkBufferSizeEii");
    int (*init_fn)(void *, int, int, void *, size_t) = opus_fn("_ZN2nn5codec21InitializeOpusDecoderEPNS0_15OpusDecoderTypeEiiPvm");
    size_t wsz = wsz_fn(rate, ch);
    void *wbuf = calloc(1, wsz ? wsz : 0x8000);
    hw_opus_dec_t *d = calloc(1, sizeof *d);
    d->magic = HW_OPUS_MGR_MAGIC;
    d->mgr = m;
    d->mgr_guest = mgr_g;
    d->work_buf = wbuf;
    d->sample_rate = rate;
    d->channels = ch > 0 ? ch : 2;
    d->frame_duration_ns = frame_dur;
    int rc = init_fn(d->soft, rate, ch, wbuf, wsz);
    if (rc != 0) { free(wbuf); free(d); return rc; }
    pthread_mutex_lock(&m->mu);
    d->next_in_mgr = m->decs;
    m->decs = d;
    m->used_decoders++;
    pthread_mutex_unlock(&m->mu);
    objmap_put(hw, d);
    return 0;
}
HLE_FORCE("_ZN2nn5codec29GetHardwareOpusDecoderManagerEPNS0_23HardwareOpusDecoderTypeE", "hwopus manager; get decoder manager",
          void *, h_codec_HwOpusGetMgr, void *hw) {
    hw_opus_dec_t *d = objmap_get(hw);
    return (d && d->magic == HW_OPUS_MGR_MAGIC) ? d->mgr_guest : NULL;
}
HLE_FORCE("_ZN2nn5codec35GetHardwareOpusDecoderFrameDurationEPKNS0_23HardwareOpusDecoderTypeE", "hwopus manager; get frame duration",
          int64_t, h_codec_HwOpusGetFrameDur, const void *hw) {
    hw_opus_dec_t *d = objmap_get(hw);
    return (d && d->magic == HW_OPUS_MGR_MAGIC) ? d->frame_duration_ns : 20000000ll;
}
HLE_FORCE("_ZN2nn5codec36EnqueueOpusDataToHardwareOpusDecoderEPNS0_23HardwareOpusDecoderTypeEPmPKvm", "hwopus manager; enqueue and decode Opus packet",
          int, h_codec_HwOpusEnqueue, void *hw, size_t *out_consumed, const void *in_buf, size_t in_size) {
    hw_opus_dec_t *d = objmap_get(hw);
    if (!d || d->magic != HW_OPUS_MGR_MAGIC || !d->mgr) return 6;
    int (*dec_fn)(void *, size_t *, int *, int16_t *, size_t, const void *, size_t) =
        opus_fn("_ZN2nn5codec21DecodeOpusInterleavedEPNS0_15OpusDecoderTypeEPmPiPsmPKvm");
    int ch = d->channels > 0 ? d->channels : 2;
    size_t max_pcm_bytes = (size_t)5760 * (size_t)ch * sizeof(int16_t);
    int16_t *tmp = malloc(max_pcm_bytes);
    if (!tmp) return 6;
    int samples = 0;
    size_t consumed = 0;
    pthread_mutex_lock(&d->mgr->mu);
    int rc = dec_fn(d->soft, &consumed, &samples, tmp, max_pcm_bytes, in_buf, in_size);
    if (out_consumed) *out_consumed = consumed;
    if (rc != 0) {
        pthread_mutex_unlock(&d->mgr->mu);
        free(tmp);
        return rc;
    }
    hw_opus_req_t *req = calloc(1, sizeof *req);
    size_t pcm_bytes = (size_t)(samples > 0 ? samples : 0) * (size_t)ch * sizeof(int16_t);
    req->pcm = pcm_bytes ? realloc(tmp, pcm_bytes) : tmp;
    if (!req->pcm) req->pcm = tmp;
    req->samples = samples;
    req->channels = ch;
    req->state = 0;
    if (d->q_tail) d->q_tail->next = req; else d->q_head = req;
    d->q_tail = req;
    d->n_waiting++;
    d->mgr->used_io_buffers++;
    pthread_mutex_unlock(&d->mgr->mu);
    return 0;
}
HLE_FORCE("_ZN2nn5codec34ExecuteHardwareOpusDecoderDecodingEPNS0_30HardwareOpusDecoderManagerTypeE", "hwopus manager; mark waiting requests complete and signal event",
          int, h_codec_HwOpusExecute, void *mgr_g) {
    hw_opus_mgr_t *m = objmap_get(mgr_g);
    if (!m) return 6;
    pthread_mutex_lock(&m->mu);
    for (hw_opus_dec_t *d = m->decs; d; d = d->next_in_mgr) {
        for (hw_opus_req_t *r = d->q_head; r; r = r->next) {
            if (r->state == 0) {
                r->state = 1;
                if (d->n_waiting > 0) d->n_waiting--;
                d->n_completed++;
            }
        }
    }
    void *ev = m->event;
    pthread_mutex_unlock(&m->mu);
    if (ev) hle_signal_system_event(ev);
    return 0;
}
HLE_FORCE("_ZN2nn5codec48DequeuePcmInterleavedDataFromHardwareOpusDecoderEPNS0_23HardwareOpusDecoderTypeEPiPsm", "hwopus manager; dequeue decoded PCM",
          int, h_codec_HwOpusDequeue, void *hw, int *out_samples, int16_t *out_buf, size_t out_size) {
    hw_opus_dec_t *d = objmap_get(hw);
    if (!d || d->magic != HW_OPUS_MGR_MAGIC || !d->mgr) return 6;
    pthread_mutex_lock(&d->mgr->mu);
    hw_opus_req_t *req = d->q_head;
    if (!req || req->state != 1) {
        pthread_mutex_unlock(&d->mgr->mu);
        if (out_samples) *out_samples = 0;
        return 6;
    }
    d->q_head = req->next;
    if (!d->q_head) d->q_tail = NULL;
    if (d->n_completed > 0) d->n_completed--;
    if (d->mgr->used_io_buffers > 0) d->mgr->used_io_buffers--;
    pthread_mutex_unlock(&d->mgr->mu);
    size_t pcm_bytes = (size_t)(req->samples > 0 ? req->samples : 0) * (size_t)req->channels * sizeof(int16_t);
    size_t copy_bytes = pcm_bytes < out_size ? pcm_bytes : out_size;
    if (out_buf && copy_bytes) memcpy(out_buf, req->pcm, copy_bytes);
    if (out_samples) *out_samples = req->samples;
    free(req->pcm);
    free(req);
    return 0;
}
HLE_FORCE("_ZN2nn5codec47GetHardwareOpusDecoderWaitingDecodeRequestCountEPKNS0_23HardwareOpusDecoderTypeE", "hwopus manager; waiting request count",
          int, h_codec_HwOpusWaitingCnt, const void *hw) {
    hw_opus_dec_t *d = objmap_get(hw);
    if (!d || d->magic != HW_OPUS_MGR_MAGIC || !d->mgr) return 0;
    pthread_mutex_lock(&d->mgr->mu);
    int v = d->n_waiting;
    pthread_mutex_unlock(&d->mgr->mu);
    return v;
}
HLE_FORCE("_ZN2nn5codec49GetHardwareOpusDecoderExecutingDecodeRequestCountEPKNS0_23HardwareOpusDecoderTypeE", "hwopus manager; executing request count",
          int, h_codec_HwOpusExecutingCnt, const void *hw) {
    (void)hw; return 0;
}
HLE_FORCE("_ZN2nn5codec49GetHardwareOpusDecoderCompletedDecodeRequestCountEPKNS0_23HardwareOpusDecoderTypeE", "hwopus manager; completed request count",
          int, h_codec_HwOpusCompletedCnt, const void *hw) {
    hw_opus_dec_t *d = objmap_get(hw);
    if (!d || d->magic != HW_OPUS_MGR_MAGIC || !d->mgr) return 0;
    pthread_mutex_lock(&d->mgr->mu);
    int v = d->n_completed;
    pthread_mutex_unlock(&d->mgr->mu);
    return v;
}

// nn::codec::HardwareOpusMultiStreamDecoder (Hyrule Warriors: Age of Calamity, SDK 9.6.0: its sound streams are multi-stream Opus): the same swap as HardwareOpusDecoder above.
// Both classes implement one interface: their 12 vtable slots match one by one (destructor×2, GetWorkBufferSize, IsInitialized, Initialize, Finalize, GetSampleRate, GetChannelCount,
// GetTotalStreamCount, GetStereoStreamCount, Reset, DecodeInterleaved); the hardware object is 0x48 bytes, the software one 0x38. Both destructors are a bare ret.
// Without it the game's KIDS resource loader never finished the first sound stream (asset/data/0x272c6efb.file) and the main thread waited for it forever (main+0x8d9bc8)
HLE_FORCE("_ZN2nn5codec30HardwareOpusMultiStreamDecoderC1Ei", "hwopus service; replaced by the SDK software OpusMultiStreamDecoder (same virtual interface)",
          void, h_codec_HwOpusMsCtor, void *self, int option) {
    (void)option; void (*f)(void *) = opus_fn("_ZN2nn5codec22OpusMultiStreamDecoderC1Ev"); f(self);
}
HLE_FORCE("_ZN2nn5codec47GetHardwareOpusMultiStreamDecoderWorkBufferSizeEiiii", "hwopus service; work buffer computed for the software decoder", size_t, h_codec_HwOpusMsWorkSize,
          int rate, int ch, int streams, int stereo) {
    size_t (*f)(int, int, int, int) = opus_fn("_ZN2nn5codec39GetOpusMultiStreamDecoderWorkBufferSizeEiiii"); return f(rate, ch, streams, stereo);
}

// The C interface to the hardware multi-stream decoder (Unicorn Overlord, SDK 16.2.4: CRI's Opus streams; GetHardwareOpusMultiStreamDecoderWorkBufferSize opened hwopus and the
// game aborted in sm::Initialize at nnMain). The same swap as the single-stream C interface above: software state per game decoder object, the work buffer sized for the software decoder.
// The software OpusMultiStreamDecoderType is 0x28 bytes (InitializeOpusMultiStreamDecoder writes up to +0x24), well inside SOFT_OPUS_STATE.
HLE_FORCE("_ZN2nn5codec47GetHardwareOpusMultiStreamDecoderWorkBufferSizeEiiiii", "hwopus service; work buffer computed for the software decoder", size_t, h_codec_HwOpusMsWorkSize5,
          int rate, int ch, int streams, int stereo, int option) {
    (void)option; size_t (*f)(int, int, int, int) = opus_fn("_ZN2nn5codec39GetOpusMultiStreamDecoderWorkBufferSizeEiiii"); return f(rate, ch, streams, stereo);
}
HLE_FORCE("_ZN2nn5codec40InitializeHardwareOpusMultiStreamDecoderEPNS0_34HardwareOpusMultiStreamDecoderTypeEiiiiPKhPvmi", "hwopus service; replaced by the software OpusMultiStreamDecoder",
          int, h_codec_HwOpusMsInit, void *hw, int rate, int ch, int streams, int stereo, const uint8_t *mapping, void *buf, size_t size, int option) {
    (void)option; int (*f)(void *, int, int, int, int, const uint8_t *, void *, size_t) = opus_fn("_ZN2nn5codec32InitializeOpusMultiStreamDecoderEPNS0_26OpusMultiStreamDecoderTypeEiiiiPKhPvm");
    void *s = objmap_get(hw); if (!s) { s = calloc(1, SOFT_OPUS_STATE); objmap_put(hw, s); }
    return f(s, rate, ch, streams, stereo, mapping, buf, size);
}
HLE_FORCE("_ZN2nn5codec38FinalizeHardwareOpusMultiStreamDecoderEPNS0_34HardwareOpusMultiStreamDecoderTypeE", "hwopus service; software OpusMultiStreamDecoder", void, h_codec_HwOpusMsFini, void *hw) {
    void (*f)(void *) = opus_fn("_ZN2nn5codec30FinalizeOpusMultiStreamDecoderEPNS0_26OpusMultiStreamDecoderTypeE");
    void *s = objmap_del(hw); if (s) { f(s); free(s); }
}
HLE_FORCE("_ZN2nn5codec43GetHardwareOpusMultiStreamDecoderSampleRateEPKNS0_34HardwareOpusMultiStreamDecoderTypeE", "hwopus service; software OpusMultiStreamDecoder", int, h_codec_HwOpusMsRate, const void *hw) {
    int (*f)(const void *) = opus_fn("_ZN2nn5codec35GetOpusMultiStreamDecoderSampleRateEPKNS0_26OpusMultiStreamDecoderTypeE"); return f(opus_soft(hw));
}
HLE_FORCE("_ZN2nn5codec45GetHardwareOpusMultiStreamDecoderChannelCountEPKNS0_34HardwareOpusMultiStreamDecoderTypeE", "hwopus service; software OpusMultiStreamDecoder", int, h_codec_HwOpusMsCh, const void *hw) {
    int (*f)(const void *) = opus_fn("_ZN2nn5codec37GetOpusMultiStreamDecoderChannelCountEPKNS0_26OpusMultiStreamDecoderTypeE"); return f(opus_soft(hw));
}
HLE_FORCE("_ZN2nn5codec49GetHardwareOpusMultiStreamDecoderTotalStreamCountEPKNS0_34HardwareOpusMultiStreamDecoderTypeE", "hwopus service; software OpusMultiStreamDecoder", int, h_codec_HwOpusMsTotal, const void *hw) {
    int (*f)(const void *) = opus_fn("_ZN2nn5codec41GetOpusMultiStreamDecoderTotalStreamCountEPKNS0_26OpusMultiStreamDecoderTypeE"); return f(opus_soft(hw));
}
HLE_FORCE("_ZN2nn5codec50GetHardwareOpusMultiStreamDecoderStereoStreamCountEPKNS0_34HardwareOpusMultiStreamDecoderTypeE", "hwopus service; software OpusMultiStreamDecoder", int, h_codec_HwOpusMsStereo, const void *hw) {
    int (*f)(const void *) = opus_fn("_ZN2nn5codec42GetOpusMultiStreamDecoderStereoStreamCountEPKNS0_26OpusMultiStreamDecoderTypeE"); return f(opus_soft(hw));
}
HLE_FORCE("_ZN2nn5codec35ResetHardwareOpusMultiStreamDecoderEPNS0_34HardwareOpusMultiStreamDecoderTypeE", "hwopus service; software OpusMultiStreamDecoder", void, h_codec_HwOpusMsReset, void *hw) {
    void (*f)(void *) = opus_fn("_ZN2nn5codec27ResetOpusMultiStreamDecoderEPNS0_26OpusMultiStreamDecoderTypeE"); f(opus_soft(hw));
}
HLE_FORCE("_ZN2nn5codec44DecodeOpusMultiStreamInterleavedWithHardwareEPNS0_34HardwareOpusMultiStreamDecoderTypeEPmPiPsmPKvm", "hwopus service; software OpusMultiStreamDecoder", int, h_codec_HwOpusMsDecode,
          void *hw, size_t *consumed, int *samples, int16_t *out, size_t out_size, const void *in, size_t in_size) {
    int (*f)(void *, size_t *, int *, int16_t *, size_t, const void *, size_t) = opus_fn("_ZN2nn5codec32DecodeOpusMultiStreamInterleavedEPNS0_26OpusMultiStreamDecoderTypeEPmPiPsmPKvm");
    return f(opus_soft(hw), consumed, samples, out, out_size, in, in_size);
}
// The hardware's decode time of the last frame (nn::TimeSpan); the software decoder runs inline on the caller's thread, so none is reported
HLE_FORCE("_ZN2nn5codec47GetHardwareOpusMultiStreamDecoderProcessingTimeEPKNS0_34HardwareOpusMultiStreamDecoderTypeE", "hwopus service; no hardware decode time", int64_t, h_codec_HwOpusMsTime, const void *hw) {
    (void)hw; return 0;
}
