#include "IdlePreset.hpp"

#include "MilkdropPreset.hpp"

#include <sstream>
#include <string>

namespace libprojectM {
namespace MilkdropPreset {

// HY300 PATCH: the idle preset is black. projectM shows it from creation until the first chosen
// preset is in, and whenever a playlist is empty; its logo and headphones must never reach a
// wall or a phone (owner, 2026-11-08). The chosen preset fades in from black instead.
std::string IdlePresets::presetText()
{    return R"([preset00]
fRating=0.000000
fGammaAdj=1.000000
fDecay=0.000000
nWaveMode=0
bAdditiveWaves=0
bModWaveAlphaByVolume=0
bMaximizeWaveColor=0
fWaveAlpha=0.000000
fWaveScale=0.000000
zoom=1.000000
rot=0.000000
warp=0.000000
dx=0.000000
dy=0.000000
sx=1.000000
sy=1.000000
wave_a=0.000000
ob_size=0.000000
ob_a=0.000000
ib_size=0.000000
ib_a=0.000000
mv_a=0.000000
per_frame_1=wave_a = 0;
)";
}

std::unique_ptr<Preset>
IdlePresets::allocate()
{
    std::istringstream in(presetText());
    return std::unique_ptr<Preset>(new MilkdropPreset(in));
}

} // namespace MilkdropPreset
} // namespace libprojectM
