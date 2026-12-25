#include <stdint.h>
#include <string.h>
#include <atomic>
#include <chrono>
#include <thread>
#include <algorithm>
#include <android/log.h>

#define BRIDGE_LOG(...) do {} while(0)

static std::atomic<bool> g_mpLinkActive{false};

struct MpPacket {
    uint8_t data[2048];
    int len;
};

static constexpr size_t RING_CAPACITY = 128;
static constexpr size_t RING_MASK = RING_CAPACITY - 1;

// Single-Producer Single-Consumer Lock-Free Ring Buffer
struct SpscRingBuffer {
    alignas(64) std::atomic<size_t> writeHead{0};
    alignas(64) std::atomic<size_t> readHead{0};
    alignas(64) std::atomic<uint32_t> overflowCount{0};
    MpPacket buffer[RING_CAPACITY];

    bool push(const uint8_t* data, int len) {
        if (!data || len <= 0 || len > 2048) return false;
        size_t w = writeHead.load(std::memory_order_relaxed);
        size_t r = readHead.load(std::memory_order_acquire);
        if (w - r >= RING_CAPACITY) {
            overflowCount.fetch_add(1, std::memory_order_relaxed);
            return false;
        }
        buffer[w & RING_MASK].len = len;
        memcpy(buffer[w & RING_MASK].data, data, len);
        writeHead.store(w + 1, std::memory_order_release);
        return true;
    }

    int pop(uint8_t* outData) {
        if (!outData) return 0;
        size_t r = readHead.load(std::memory_order_relaxed);
        size_t w = writeHead.load(std::memory_order_acquire);
        if (r == w) {
            return 0;
        }
        int len = buffer[r & RING_MASK].len;
        if (len > 0 && len <= 2048) {
            memcpy(outData, buffer[r & RING_MASK].data, len);
        } else {
            len = 0;
        }
        readHead.store(r + 1, std::memory_order_release);
        return len;
    }

    void clear() {
        readHead.store(0, std::memory_order_relaxed);
        writeHead.store(0, std::memory_order_relaxed);
        overflowCount.store(0, std::memory_order_relaxed);
    }

    size_t size() const {
        size_t w = writeHead.load(std::memory_order_relaxed);
        size_t r = readHead.load(std::memory_order_relaxed);
        return (w >= r) ? (w - r) : 0;
    }

    bool empty() const {
        return writeHead.load(std::memory_order_relaxed) == readHead.load(std::memory_order_relaxed);
    }
};

static SpscRingBuffer s_queueP1toP2; // P1 produce -> P2 consume
static SpscRingBuffer s_queueP2toP1; // P2 produce -> P1 consume

// Instance Wi-Fi hardware state in real-time
struct InstanceWifiState {
    alignas(64) std::atomic<bool> rx_active{false};       // (W_RXCnt & 0x8000) != 0
    alignas(64) std::atomic<uint16_t> aid_mask{0};        // (1 << W_AIDLow) if W_AIDLow > 0
    alignas(64) std::atomic<bool> reply_armed{false};     // (W_TXSlotReply1 & 0x8000) || (W_TXSlotReply2 & 0x8000)
};

static InstanceWifiState g_WifiState[2]; // [0] = P1, [1] = P2

static std::atomic<int> s_vblankCount{0};
static std::atomic<int> s_vblankSense{0};
static std::atomic<int> g_mpProfile{1};

extern "C" {

__attribute__((visibility("default")))
void sf_mp_update_wifi_state(int instance_id, bool rx_active, uint16_t aid_mask, bool reply_armed) {
    if (instance_id < 0 || instance_id > 1) return;
    g_WifiState[instance_id].rx_active.store(rx_active, std::memory_order_relaxed);
    g_WifiState[instance_id].aid_mask.store(aid_mask, std::memory_order_relaxed);
    g_WifiState[instance_id].reply_armed.store(reply_armed, std::memory_order_release);
}

__attribute__((visibility("default")))
bool sf_mp_can_peer_reply(int instance_id, uint16_t client_mask) {
    if (!g_mpLinkActive.load(std::memory_order_relaxed)) return false;
    int otherIdx = (instance_id == 0) ? 1 : 0;

    // 1. Peer Wi-Fi receiver must be active
    if (!g_WifiState[otherIdx].rx_active.load(std::memory_order_relaxed)) return false;

    // 2. Peer must have an AID matching client_mask.
    // Note: On real DS hardware, an associated client ALWAYS replies to an MP CMD frame
    // matching its AID bit — either with TXSlotReply1/2 if armed, or with SendMPDefaultReply() (0x0158)
    // if not armed. Requiring reply_armed here caused P1 to skip waiting for P2's default reply!
    uint16_t peerAidMask = g_WifiState[otherIdx].aid_mask.load(std::memory_order_relaxed);
    if (!(peerAidMask & client_mask)) return false;

    return true;
}

__attribute__((visibility("default")))
bool sf_mp_has_pending_packets(int instance_id) {
    if (!g_mpLinkActive.load(std::memory_order_relaxed)) return false;
    const SpscRingBuffer& q = (instance_id == 0) ? s_queueP2toP1 : s_queueP1toP2;
    return !q.empty();
}

__attribute__((visibility("default")))
void sf_mp_set_profile(int profile) {
    g_mpProfile.store(profile, std::memory_order_release);
    BRIDGE_LOG("MP Profile set to %d", profile);
}

__attribute__((visibility("default")))
int sf_mp_get_profile() {
    return g_mpProfile.load(std::memory_order_acquire);
}

__attribute__((visibility("default")))
void sf_mp_set_link_active(bool active) {
    g_mpLinkActive.store(active, std::memory_order_release);
}

__attribute__((visibility("default")))
bool sf_mp_is_link_active() {
    return g_mpLinkActive.load(std::memory_order_acquire);
}

__attribute__((visibility("default")))
void sf_mp_reset_queues() {
    s_queueP1toP2.clear();
    s_queueP2toP1.clear();
    s_vblankCount.store(0, std::memory_order_relaxed);
    s_vblankSense.store(0, std::memory_order_relaxed);
    for (int i = 0; i < 2; i++) {
        g_WifiState[i].rx_active.store(false, std::memory_order_relaxed);
        g_WifiState[i].aid_mask.store(0, std::memory_order_relaxed);
        g_WifiState[i].reply_armed.store(false, std::memory_order_relaxed);
    }
}

__attribute__((visibility("default")))
void sf_mp_sync_slice() {
    if (!g_mpLinkActive.load(std::memory_order_relaxed)) return;
    int sense = s_vblankSense.load(std::memory_order_acquire);
    if (s_vblankCount.fetch_add(1, std::memory_order_acq_rel) == 1) {
        s_vblankCount.store(0, std::memory_order_relaxed);
        s_vblankSense.store(1 - sense, std::memory_order_release);
    } else {
        auto start = std::chrono::steady_clock::now();
        while (s_vblankSense.load(std::memory_order_acquire) == sense) {
            if (!g_mpLinkActive.load(std::memory_order_relaxed)) break;
            if (std::chrono::duration_cast<std::chrono::microseconds>(
                    std::chrono::steady_clock::now() - start).count() >= 350) {
                // Timeout reached: reset barrier count so next slice remains aligned
                s_vblankCount.store(0, std::memory_order_relaxed);
                s_vblankSense.store(1 - sense, std::memory_order_release);
                break;
            }
            #if defined(__aarch64__) || defined(__arm__)
            asm volatile("yield");
            #endif
        }
    }
}

__attribute__((visibility("default")))
void sf_mp_sync_vblank() {
    if (!g_mpLinkActive.load(std::memory_order_relaxed)) return;
    int sense = s_vblankSense.load(std::memory_order_acquire);
    if (s_vblankCount.fetch_add(1, std::memory_order_acq_rel) == 1) {
        s_vblankCount.store(0, std::memory_order_relaxed);
        s_vblankSense.store(1 - sense, std::memory_order_release);
    } else {
        auto start = std::chrono::steady_clock::now();
        while (s_vblankSense.load(std::memory_order_acquire) == sense) {
            if (std::chrono::duration_cast<std::chrono::microseconds>(
                    std::chrono::steady_clock::now() - start).count() >= 1500) {
                break;
            }
            #if defined(__aarch64__) || defined(__arm__)
            asm volatile("yield");
            #endif
        }
    }
}

__attribute__((visibility("default")))
int sf_mp_send(int instance_id, const uint8_t* data, int len) {
    if (!g_mpLinkActive.load(std::memory_order_relaxed)) return 0;
    if (!data || len <= 0 || len > 2048) return 0;

    if (instance_id == 0) {
        s_queueP1toP2.push(data, len);
    } else {
        s_queueP2toP1.push(data, len);
    }
    return len;
}

__attribute__((visibility("default")))
int sf_mp_recv(int instance_id, uint8_t* data, int /*wait_us_ignored*/) {
    if (!g_mpLinkActive.load(std::memory_order_relaxed)) return 0;
    if (!data) return 0;

    SpscRingBuffer& q = (instance_id == 0) ? s_queueP2toP1 : s_queueP1toP2;

    // Pure 0-nanosecond non-blocking pop: NEVER while, yield, or steady_clock
    return q.pop(data);
}

} // extern "C"
