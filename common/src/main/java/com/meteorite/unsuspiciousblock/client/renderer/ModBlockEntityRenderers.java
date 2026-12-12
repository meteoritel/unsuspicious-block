package com.meteorite.unsuspiciousblock.client.renderer;

import com.meteorite.unsuspiciousblock.core.blockentity.ModBlockEntities;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

import java.util.function.Function;

/** 方块实体渲染器的客户端清单。 */
public final class ModBlockEntityRenderers {
    private ModBlockEntityRenderers() {
    }

    /** 在平台注册事件中解析类型，并传入无位置模型的粒子纹理读取方式。 */
    public static void forEach(RendererRegistrar registrar, Function<BakedModel, TextureAtlasSprite> particleIcon) {
        registrar.register(ModBlockEntities.POTTERY_WHEEL.get(), context -> new PotteryWheelRenderer(context, particleIcon));
    }

    /** 保留方块实体类型与 renderer provider 的泛型对应关系。 */
    @FunctionalInterface
    public interface RendererRegistrar {
        /** 将同类型的方块实体与渲染工厂交给平台。 */
        <T extends BlockEntity> void register(BlockEntityType<T> type, BlockEntityRendererProvider<T> provider);
    }
}
