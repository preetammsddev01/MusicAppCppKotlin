#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>

namespace aether {

constexpr int kNumEqBands = 10;
constexpr int kMaxChannels = 8;
constexpr double kBandFrequenciesHz[kNumEqBands] = {
    31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0
};

enum class PcmEncoding : int32_t {
    Pcm16Bit = 0,
    Pcm24Bit = 1,
    Pcm32Bit = 2,
    PcmFloat = 3
};

struct BiquadCoeffs {
    double b0 = 1.0;
    double b1 = 0.0;
    double b2 = 0.0;
    double a1 = 0.0;
    double a2 = 0.0;
    bool active = false;
};

struct BiquadState {
    double z1[kMaxChannels]{};
    double z2[kMaxChannels]{};

    void reset() {
        for (int ch = 0; ch < kMaxChannels; ++ch) {
            z1[ch] = 0.0;
            z2[ch] = 0.0;
        }
    }

    inline double processSample(const BiquadCoeffs& c, double x, int ch) {
        if (!c.active) return x;
        const double y = c.b0 * x + z1[ch];
        z1[ch] = c.b1 * x - c.a1 * y + z2[ch];
        z2[ch] = c.b2 * x - c.a2 * y;
        return y;
    }
};

struct ParamSnapshot {
    int32_t sampleRateHz = 44100;
    int32_t channelCount = 2;
    PcmEncoding encoding = PcmEncoding::Pcm16Bit;
    bool active = false;

    double preampLinear = 1.0;
    std::array<BiquadCoeffs, kNumEqBands> eqCoeffs{};
    BiquadCoeffs bassShelfCoeffs{};

    // Walkman-inspired Hi-Res Clarity stage: sibilance softening + airy silk shelf + subtle HF detail
    BiquadCoeffs claritySmoothCoeffs{};
    BiquadCoeffs clarityAirCoeffs{};
    BiquadCoeffs airExciterHpCoeffs{};
    double airExciterMix = 0.0;

    // All-pass phase decorrelator parameters for artifact-free M/S spatial width
    bool applyVirtualizer = false;
    double stereoWidth = 1.0;
    double virtualizerMix = 0.0;
};

class AetherDspEngine {
public:
    AetherDspEngine();

    void configure(int32_t sampleRateHz, int32_t channelCount, PcmEncoding encoding);
    void resetState();
    void updateParameters(
        bool enabled,
        const float* bandGainsDb,
        int32_t bandCount,
        int32_t bassBoostStrength,
        int32_t virtualizerStrength,
        int32_t hiResClarityStrength
    );

    bool isProcessingActive() const;

    void processFrames(
        const uint8_t* input,
        uint8_t* output,
        int32_t frameCount
    );

private:
    void publishSnapshotLocked();
    void buildSnapshotLocked(ParamSnapshot& out) const;
    void resetAudioThreadState();

    static void configurePeakingBiquad(
        BiquadCoeffs& coeffs,
        double freqHz,
        double sampleRateHz,
        double q,
        double gainDb
    );
    static void configureLowShelfBiquad(
        BiquadCoeffs& coeffs,
        double freqHz,
        double sampleRateHz,
        double slope,
        double gainDb
    );
    static void configureHighShelfBiquad(
        BiquadCoeffs& coeffs,
        double freqHz,
        double sampleRateHz,
        double slope,
        double gainDb
    );
    static void configureHighPassBiquad(
        BiquadCoeffs& coeffs,
        double freqHz,
        double sampleRateHz,
        double q
    );

    // Protects only control-thread parameter writers; never acquired on the audio render thread.
    mutable std::mutex writerMutex_;

    // Writer-side source parameters
    int32_t sampleRateHz_ = 44100;
    int32_t channelCount_ = 2;
    PcmEncoding encoding_ = PcmEncoding::Pcm16Bit;
    bool dspEnabled_ = true;
    std::array<float, kNumEqBands> bandGainsDb_{};
    int32_t bassBoostStrength_ = 0;
    int32_t virtualizerStrength_ = 0;
    int32_t hiResClarityStrength_ = 0;

    // Wait-free ARM64-safe seqlock snapshot for real-time audio thread reads
    ParamSnapshot snapshot_{};
    std::atomic<uint64_t> snapshotSeq_{0};
    std::atomic<bool> processingActive_{false};
    std::atomic<uint64_t> resetGeneration_{0};

    // Audio-thread-only cached copy & filter delay state (never touched by writer threads)
    ParamSnapshot lastGoodSnapshot_{};
    uint64_t lastSeenResetGeneration_ = 0;
    std::array<BiquadState, kNumEqBands> eqStates_{};
    BiquadState bassShelfState_{};
    BiquadState claritySmoothState_{};
    BiquadState clarityAirState_{};
    BiquadState airExciterHpState_{};
    double sideApZ1_ = 0.0;
};

}  // namespace aether
