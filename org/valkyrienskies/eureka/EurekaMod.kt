package org.valkyrienskies.eureka

import org.valkyrienskies.eureka.ship.EurekaShipControl
import org.valkyrienskies.mod.common.ValkyrienSkiesMod

object EurekaMod {
    const val MOD_ID = "vs_eureka"

    @JvmStatic
    fun init() {
        // VS 2.5 要求附件类先在 core 里注册，否则 setAttachment 会抛
        // IllegalArgumentException: ... attachment with unregistered class
        // EurekaShipControl 只是运行期状态，用 transient 序列化即可（船重新加载后由 helm 的 tick 重建）
        ValkyrienSkiesMod.vsCore.registerAttachment(EurekaShipControl::class.java) {
            useTransientSerializer()
        }
        EurekaBlocks.register()
        EurekaBlockEntities.register()
        EurekaItems.register()
        EurekaScreens.register()
        EurekaEntities.register()
        EurekaWeights.register()
        // VS 2.5 dropped VsiCore.registerConfigLegacy(), so addon configs are no longer injected
        // into the VS config model. EurekaConfig is instead backed by a real NeoForge
        // ModConfigSpec built on VSConfigApi + EurekaConfig.SERVER, registered from the
        // platform module (EurekaModForge.registerEurekaConfig).
    }

    @JvmStatic
    fun initClient() {
        EurekaClientScreens.register()
    }
}
