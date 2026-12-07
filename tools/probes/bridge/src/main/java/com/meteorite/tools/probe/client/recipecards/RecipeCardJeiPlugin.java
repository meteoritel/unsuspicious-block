package com.meteorite.tools.probe.client.recipecards;

import com.meteorite.tools.probe.ProbeBridge;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.function.Consumer;

/** 提供当前 JEI runtime，避免工具读取 JEI 内部静态状态。 */
@JeiPlugin
public final class RecipeCardJeiPlugin implements IModPlugin {
    private static final Consumer<RenderFrameEvent.Post> AFTER_FRAME = RecipeCardExports::afterFrame;
    private static IJeiRuntime runtime;

    @Override
    public ResourceLocation getPluginUid() {
        return ResourceLocation.fromNamespaceAndPath(ProbeBridge.ID, "export");
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime available) {
        if (runtime == available) {
            return;
        }
        onRuntimeUnavailable();
        NeoForge.EVENT_BUS.addListener(RenderFrameEvent.Post.class, AFTER_FRAME);
        runtime = available;
    }

    @Override
    public void onRuntimeUnavailable() {
        if (runtime == null) {
            return;
        }
        runtime = null;
        NeoForge.EVENT_BUS.unregister(AFTER_FRAME);
        RecipeCardExports.runtimeUnavailable();
        RecipeCardProbe.invalidateSelection();
    }

    /** 返回已就绪的 runtime；未进入世界或 JEI 重载期间明确失败。 */
    static IJeiRuntime requireRuntime() {
        if (runtime == null) {
            throw new IllegalStateException("JEI 尚未就绪，请进入世界并等待配方加载完成");
        }
        return runtime;
    }
}
