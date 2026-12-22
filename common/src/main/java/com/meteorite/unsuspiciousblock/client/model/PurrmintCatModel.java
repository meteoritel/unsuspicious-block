package com.meteorite.unsuspiciousblock.client.model;

import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintPose;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.client.animation.AnimationDefinition;
import net.minecraft.client.animation.KeyframeAnimations;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.animal.Cat;
import org.jetbrains.annotations.NotNull;
import org.joml.Vector3f;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 复用原版猫的躯干、腿和尾巴，动作期间将头部拆成能独立运动的鼻子、耳朵和眼皮。 */
public final class PurrmintCatModel extends HierarchicalModel<Cat> {
    private static final int TAIL_BLEND_TICKS = 6;
    private final ModelPart root;
    private final List<ModelPart> parts;
    private final List<ModelPart> heads;
    private final Vector3f sample = new Vector3f();

    /** 绑定当前渲染层烘焙的部件，使项圈和毛皮使用同一套动作。 */
    public PurrmintCatModel(ModelPart cat) {
        ModelPart head = createHead();
        heads = List.of(head);
        root = new ModelPart(List.of(), Map.of(
                "head", head, "body", cat.getChild("body"),
                "front_left_leg", cat.getChild("left_front_leg"),
                "front_right_leg", cat.getChild("right_front_leg"),
                "back_left_leg", cat.getChild("left_hind_leg"),
                "back_right_leg", cat.getChild("right_hind_leg"),
                "tail", cat.getChild("tail1"), "tail2", cat.getChild("tail2")));
        parts = root.getAllParts().toList();
    }

    private static ModelPart createHead() {
        var mesh = new MeshDefinition();
        var head = mesh.getRoot().addOrReplaceChild("head", CubeListBuilder.create()
                .texOffs(0, 0).addBox(-2.5F, -2, -3, 5, 4, 5), PartPose.offset(0, 15, -9));
        head.addOrReplaceChild("nose", CubeListBuilder.create()
                .texOffs(0, 24).addBox(-1.5F, -1, -1.2F, 3, 2, 2), PartPose.offset(0, 0.98F, -2.8F));
        head.addOrReplaceChild("right_ear", CubeListBuilder.create()
                .texOffs(0, 10).addBox(-0.5F, -1, -1, 1, 1, 2), PartPose.offset(-1.5F, -2, 1));
        head.addOrReplaceChild("left_ear", CubeListBuilder.create()
                .texOffs(6, 10).addBox(-0.5F, -1, -1, 1, 1, 2), PartPose.offset(1.5F, -2, 1));

        // 采样双眼中间的毛色，让眼皮跟随当前猫的皮肤。
        var upper = CubeListBuilder.create();
        var lower = CubeListBuilder.create();
        for (int side : new int[]{-1, 1}) {
            upper.texOffs(7, 6).addBox(side * 0.715F - 0.5F, -1, -3.015F, 1, 1, 0, Set.of(Direction.NORTH));
            lower.texOffs(7, 6).addBox(side * 2 - 0.5F, 0, -3.02F, 1, 1, 0, Set.of(Direction.NORTH));
        }
        head.addOrReplaceChild("eyelids", upper, PartPose.offset(0, -0.92F, 0));
        head.addOrReplaceChild("lower_lids", lower, PartPose.ZERO);
        return head.bake(64, 32);
    }

    @Override
    public @NotNull ModelPart root() {
        return root;
    }

    /** 由原版幼体渲染路径处理头身的不同缩放。 */
    public List<ModelPart> heads() {
        return heads;
    }

    /** 猫模型跨实体复用，交还给原版前同时清除旋转、位移与缩放。 */
    public void reset() {
        parts.forEach(ModelPart::resetPose);
    }

    @Override
    public void setupAnim(@NotNull Cat cat, float limbSwing, float limbSwingAmount, float ageInTicks, float yaw, float pitch) {
        var animation = Services.CAT.purrmintAnimation(cat);
        PurrmintPose pose = animation.pose();
        float partialTick = ageInTicks - cat.tickCount;
        float tick = Mth.clamp(cat.level().getGameTime() - animation.startedAt() + partialTick,
                0, pose.ticks());
        float blend = 1;
        if (pose == PurrmintPose.SCENT_ENTER) {
            blend = Math.min(1, tick / TAIL_BLEND_TICKS);
        } else if (pose.isRestExit()) {
            blend = Math.min(1, (pose.ticks() - tick) / TAIL_BLEND_TICKS);
        }

        ModelPart base = root.getChild("tail");
        ModelPart tip = root.getChild("tail2");
        float baseAngle = base.xRot;
        float tipAngle = tip.xRot;
        reset();
        ModelPart lids = root.getChild("head").getChild("eyelids");
        lids.xScale = 2.07F;
        lids.yScale = 1.08F;
        root.getChild("front_left_leg").x = 1.1F;
        root.getChild("front_right_leg").x = -1.1F;
        base.y = Mth.lerp(blend, base.y, 15.5F);
        base.xRot = Mth.lerp(blend, baseAngle, Mth.HALF_PI);
        tip.y = Mth.lerp(blend, tip.y, 15.5F);
        tip.z = Mth.lerp(blend, tip.z, 16.0F);
        tip.xRot = Mth.lerp(blend, tipAngle, Mth.HALF_PI);
        KeyframeAnimations.animate(this, clip(pose), (long) (tick * 50), 1.0F, sample);
    }

    private static AnimationDefinition clip(PurrmintPose pose) {
        return switch (pose) {
            case SCENT_ENTER -> PurrmintAnimations.SCENT_ENTER;
            case SCENT_LOOP -> PurrmintAnimations.SCENT_LOOP;
            case SCENT_EXIT -> PurrmintAnimations.SCENT_EXIT;
            case LOAF_ENTER -> PurrmintAnimations.LOAF_ENTER;
            case LOAF_LOOP -> PurrmintAnimations.LOAF_LOOP;
            case LOAF_NOD -> PurrmintAnimations.LOAF_NOD;
            case LOAF_EAR -> PurrmintAnimations.LOAF_EAR;
            case LOAF_EXIT -> PurrmintAnimations.LOAF_EXIT;
            case REST_ENTER -> PurrmintAnimations.REST_ENTER;
            case REST_LOOP -> PurrmintAnimations.REST_LOOP;
            case REST_BLINK -> PurrmintAnimations.REST_BLINK;
            case REST_EXIT -> PurrmintAnimations.REST_EXIT;
            case LOUNGE_ENTER -> PurrmintAnimations.LOUNGE_ENTER;
            case LOUNGE_LOOP -> PurrmintAnimations.LOUNGE_LOOP;
            case LOUNGE_STRETCH -> PurrmintAnimations.LOUNGE_STRETCH;
            case LOUNGE_EXIT -> PurrmintAnimations.LOUNGE_EXIT;
            case IDLE -> throw new IllegalArgumentException("空闲姿态由原版猫模型处理");
        };
    }
}
