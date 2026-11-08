package dev.msc.ui.paperdoll;

import dev.msc.ui.paperdoll.defaults.IdleMicroAnimation;
import dev.msc.ui.paperdoll.random.ArmRaiseAnimation;
import dev.msc.ui.paperdoll.random.ArmSwingAnimation;
import dev.msc.ui.paperdoll.random.BreatheAnimation;
import dev.msc.ui.paperdoll.random.HeadTiltAnimation;
import dev.msc.ui.paperdoll.random.LeanAnimation;
import dev.msc.ui.paperdoll.random.StretchAnimation;
import dev.msc.ui.paperdoll.random.SwayAnimation;
import dev.msc.ui.paperdoll.trigger.SpinTwitchAnimation;

/** PaperDoll 动作注册表；MainMenu 只按 kind 取动作，不再写动作数学。 */
public final class PaperDollAnimations {
    public static final PaperDollAnimation IDLE_MICRO = new IdleMicroAnimation();
    public static final PaperDollAnimation SPIN_TWITCH = new SpinTwitchAnimation();
    public static final PaperDollAnimation[] RANDOM = {
            new SwayAnimation(),
            new ArmSwingAnimation(),
            new ArmRaiseAnimation(),
            new BreatheAnimation(),
            new StretchAnimation(),
            new LeanAnimation(),
            new HeadTiltAnimation()
    };

    public static PaperDollAnimation random(int kind) {
        return RANDOM[Math.floorMod(kind, RANDOM.length)];
    }

    private PaperDollAnimations() {
    }
}
