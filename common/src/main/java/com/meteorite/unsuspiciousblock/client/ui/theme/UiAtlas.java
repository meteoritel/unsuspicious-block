package com.meteorite.unsuspiciousblock.client.ui.theme;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiNineSlice;
import com.meteorite.meteosuikit.api.style.UiSkinImages;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.Status;
import net.minecraft.Util;
import net.minecraft.resources.ResourceLocation;

/**
 * 全模组共享 UI 图标与控件皮肤图集注册表，统一从 {@code textures/gui/ui_atlas.png}取样。
 */
public final class UiAtlas {
    /**
     * 统一 UI 图集资源路径。
     */
    public static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(
            Constants.MOD_ID, "textures/gui/ui_atlas.png");

    /**
     * 图集总宽度（像素）。
     */
    public static final int ATLAS_WIDTH = 256;

    /**
     * 图集总高度（像素）。
     */
    public static final int ATLAS_HEIGHT = 160;

    /**
     * 常规小图标的取样边长（像素）。
     */
    public static final int ICON_SIZE = 10;

    /**
     * 通用、目录、日志、场景和独立界面的 10×10 图标。
     */
    public enum Icon {
        CLOSE(4, 4),
        BACK(16, 4),
        GEAR(28, 4),
        HELP(40, 4),
        ENABLED(52, 4),
        CHECK(ENABLED),
        DISABLED(64, 4),
        COPY(76, 4),

        SEARCH(4, 22),
        SHOW_LOCKED(16, 22),
        HIDE_LOCKED(28, 22),
        TREE_COLLAPSED(40, 22),
        TREE_EXPANDED(52, 22),
        CHILD_BADGE(64, 22),

        SORT_DEFAULT(4, 34),
        SORT_NAME(16, 34),
        SORT_ITEM_COUNT(28, 34),
        SORT_FAVORITE(40, 34),
        FAVORITE_BADGE(SORT_FAVORITE),
        SORT_UNLOCK(52, 34),
        SORT_UPDATE_TIME(64, 34),
        ARROW_UP(76, 34),
        ARROW_DOWN(88, 34),

        PENCIL(4, 51),
        CLOCK(16, 51),
        BIOME(28, 51),
        DIMENSION(40, 51),
        TRASH_EMPTY(52, 51),
        TRASH_FULL(64, 51),
        SQUARE(76, 51),
        GROUP(88, 51),
        NOTE_BADGE(4, 63),
        NOTE_BADGE_HOVER(16, 63),
        CHECKBOX_UNCHECKED(28, 63),
        CHECKBOX_CHECKED(40, 63),

        POTTERY_ENABLED(4, 80),
        POTTERY_DISABLED(16, 80),
        POTTERY_REDSTONE(28, 80),
        POTTERY_LIGHTBOX_CLOSE(40, 80),
        POTTERY_LIGHTBOX_RESET(52, 80),
        POTTERY_LIGHTBOX_MINUS(64, 80),
        POTTERY_LIGHTBOX_PLUS(76, 80),
        DARK_TRACKED(100, 80),
        DARK_UNTRACKED(112, 80),

        PARAMS(4, 97),
        RECOMMEND(40, 97),
        BRANCH_ARROW(76, 97),
        CHEVRON_DOWN(88, 97),
        CHEVRON_UP(100, 97),
        NOTICE(112, 97),
        EXPAND(4, 121),
        RESET(16, 121),
        MINUS(28, 121),
        PLUS(40, 121),
        PAN_LOCK(52, 121),
        PAN_UNLOCK(64, 121),

        HELP_CREAM(216, 79);

        private final UiIcon sprite;

        Icon(int u, int v) {
            this.sprite = smallSprite(u, v);
        }

        Icon(Icon shared) {
            this.sprite = shared.sprite;
        }
    }

    /**
     * 书本左侧阶梯标签底板种类。
     */
    public enum SideTabKind {
        MANAGEMENT(sprite(190, 33, 24, 20), sprite(216, 33, 24, 20)),
        HELP(sprite(190, 55, 24, 20), sprite(216, 55, 24, 20));

        private final UiIcon normal;
        private final UiIcon hover;

        SideTabKind(UiIcon normal, UiIcon hover) {
            this.normal = normal;
            this.hover = hover;
        }
    }

    private static final int STATUS_BADGE_SIZE = 12;
    private static final long QUERYING_FRAME_MS = 180L;
    private static final long RETRIEVING_FRAME_MS = 170L;
    private static final long PENDING_FRAME_MS = 240L;

    private static final UiIcon STATUS_UNCOMPUTED_BADGE = sprite(4, 140, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE);
    private static final UiIcon STATUS_CACHED_BADGE = sprite(32, 140, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE);
    private static final UiIcon STATUS_FAILED_BADGE = sprite(46, 140, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE);
    private static final UiIcon STATUS_QUERYING_BADGE = animatedBadge(new UiIcon[]{
            sprite(76, 109, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE),
            sprite(90, 109, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE),
            sprite(104, 109, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE),
            sprite(118, 109, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE)
    }, QUERYING_FRAME_MS);
    private static final UiIcon STATUS_RETRIEVING_BADGE = animatedBadge(new UiIcon[]{
            sprite(76, 123, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE),
            sprite(90, 123, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE),
            sprite(104, 123, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE),
            sprite(118, 123, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE)
    }, RETRIEVING_FRAME_MS);
    private static final UiIcon STATUS_PENDING_BADGE = animatedBadge(new UiIcon[]{
            sprite(76, 63, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE),
            sprite(90, 63, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE),
            sprite(18, 140, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE),
            sprite(104, 63, STATUS_BADGE_SIZE, STATUS_BADGE_SIZE)
    }, PENDING_FRAME_MS);

    /**
     * 未知/未解锁物品与路径槽位的 16×16 占位图标。
     */
    public static final UiIcon UNKNOWN_ITEM = sprite(92, 4, 16, 16);

    /**
     * 同步玩家自身状态按钮专用 10×10 图标。
     */
    public static final UiIcon SYNC_PLAYER = smallSprite(16, 97);

    /**
     * 只读条件/门槛未满足（阻塞）状态 10×10 图标，区别于可点击复选框。
     */
    public static final UiIcon STATUS_BLOCKED = smallSprite(52, 97);

    /**
     * 幸运参数指示 10×10 图标。
     */
    public static final UiIcon LUCK_ICON = smallSprite(28, 97);

    /**
     * 三态场景条件「不限」状态 10×10 图标（羊皮纸方框 + 暖褐横杠）。
     */
    public static final UiIcon TRISTATE_UNSET = smallSprite(4, 109);

    /**
     * 三态场景条件「不满足」状态 10×10 图标（羊皮纸方框 + 朱红叉），与互斥锁定区分。
     */
    public static final UiIcon TRISTATE_FALSE = smallSprite(16, 109);

    /**
     * 模组联动开关「已计入」状态 10×10 拨动图标。
     */
    public static final UiIcon TOGGLE_ON = smallSprite(40, 109);

    /**
     * 模组联动开关「已排除」状态 10×10 拨动图标。
     */
    public static final UiIcon TOGGLE_OFF = smallSprite(28, 109);

    /**
     * 环境范围单选「已选中」10×10 圆点图标。
     */
    public static final UiIcon RADIO_SELECTED = smallSprite(64, 109);

    /**
     * 环境范围单选「未选中」10×10 圆环图标。
     */
    public static final UiIcon RADIO_UNSELECTED = smallSprite(52, 109);

    /**
     * 场景分支「随机触发」状态 10×10 骰子图标。
     */
    public static final UiIcon CHANCE_DICE = smallSprite(64, 97);

    /** 暗底 Tooltip：产出概率 / 随机触发（琥珀金骰子，10×10）。 */
    public static final UiIcon TT_CHANCE = smallSprite(132, 4);
    /** 暗底 Tooltip：累计获得数量（暖金宝囊，10×10）。 */
    public static final UiIcon TT_COUNT = smallSprite(144, 4);
    /** 暗底 Tooltip：单次掉落数量（双层叠块，10×10）。 */
    public static final UiIcon TT_STACK = smallSprite(156, 4);
    /** 暗底 Tooltip：维度条件（紫色传送门框，10×10）。 */
    public static final UiIcon TT_DIMENSION = smallSprite(168, 4);
    /** 暗底 Tooltip：生物群系条件（嫩绿小树，10×10）。 */
    public static final UiIcon TT_BIOME = smallSprite(180, 4);
    /** 暗底 Tooltip：结构条件（砂石遗迹拱门，10×10）。 */
    public static final UiIcon TT_STRUCTURE = smallSprite(192, 4);
    /** 暗底 Tooltip：玩家触发 / 击杀条件（冰青玩家剪影，10×10）。 */
    public static final UiIcon TT_PLAYER = smallSprite(204, 4);
    /** 暗底 Tooltip：工具要求（银蓝像素镐，10×10）。 */
    public static final UiIcon TT_TOOL = smallSprite(216, 4);
    /** 暗底 Tooltip：附魔要求 / 附魔效果（亮紫附魔书，10×10）。 */
    public static final UiIcon TT_ENCHANT = smallSprite(228, 4);
    /** 暗底 Tooltip：天气要求（晴雨云滴，10×10）。 */
    public static final UiIcon TT_WEATHER = smallSprite(132, 16);
    /** 暗底 Tooltip：时间段要求（暖阳时钟，10×10）。 */
    public static final UiIcon TT_TIME = smallSprite(144, 16);
    /** 暗底 Tooltip：幸运增率 / 幸运门槛（四叶草上升，10×10）。 */
    public static final UiIcon TT_LUCK_UP = smallSprite(156, 16);
    /** 暗底 Tooltip：幸运降率（四叶草下降，10×10）。 */
    public static final UiIcon TT_LUCK_DOWN = smallSprite(168, 16);
    /** 暗底 Tooltip：模组联动来源（湖青拼图块，10×10）。 */
    public static final UiIcon TT_MOD = smallSprite(180, 16);
    /** 暗底 Tooltip：模组特殊 / 未知规则（亮金星辉，10×10）。 */
    public static final UiIcon TT_SPECIAL = smallSprite(192, 16);
    /** 暗底 Tooltip：生成效果（亮紫药瓶，10×10）。 */
    public static final UiIcon TT_EFFECT = smallSprite(204, 16);
    /** 暗底 Tooltip：通用位置 / 坐标 / 光照条件（浅金指南针，10×10）。 */
    public static final UiIcon TT_LOCATION = smallSprite(216, 16);
    /** 暗底 Tooltip：宽屏灯箱引导（琥珀展开框，10×10）。 */
    public static final UiIcon TT_LIGHTBOX = smallSprite(228, 16);

    /**
     * 猫之恩惠 HUD 专用可染色中性猫爪图标（16×16）。
     */
    public static final UiIcon CAT_FAVOR_HUD = sprite(110, 4, 16, 16);

    /**
     * 欢迎页 GitHub 外链 16×16 像素图标。
     */
    public static final UiIcon EXTERNAL_GITHUB = sprite(72, 138, 16, 16);

    /**
     * 欢迎页 CurseForge 外链 16×16 像素图标。
     */
    public static final UiIcon EXTERNAL_CURSEFORGE = sprite(90, 138, 16, 16);

    /**
     * 欢迎页 Modrinth 外链 16×16 像素图标。
     */
    public static final UiIcon EXTERNAL_MODRINTH = sprite(108, 138, 16, 16);

    /**
     * 通用柔和圆角指标药丸 / 卡片底板（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice STAT_PILL = nineSlice(208, 109, 12, 3);

    /**
     * 轻量浅底圆角卡片底板（用于空状态、详情底衬，9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice STAT_PILL_SUBTLE = nineSlice(222, 109, 12, 3);

    /**
     * 场景页「当前可获得」分组圆角胶囊底板（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice SECTION_PILL_AVAILABLE = nineSlice(208, 123, 12, 3);

    /**
     * 场景页「需调整条件」分组圆角胶囊底板（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice SECTION_PILL_BLOCKED = nineSlice(222, 123, 12, 3);

    /**
     * 拟物内凹物品插槽底框（9-slice，12×12，corner=2）。
     */
    public static final UiNineSlice SLOT_INSET = nineSlice(236, 109, 12, 2);

    /**
     * 拟物内凹物品插槽悬停高亮态底框（9-slice，12×12，corner=2）。
     */
    public static final UiNineSlice SLOT_INSET_HOVER = nineSlice(236, 123, 12, 2);

    /**
     * 欢迎页分类九宫格圆角卡片常态（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice CATEGORY_CARD_NORMAL = nineSlice(208, 95, 12, 3);

    /**
     * 欢迎页分类九宫格圆角卡片悬停态（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice CATEGORY_CARD_HOVER = nineSlice(222, 95, 12, 3);

    /**
     * 欢迎页分类九宫格圆角卡片选中态（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice CATEGORY_CARD_SELECTED = nineSlice(236, 95, 12, 3);

    /**
     * Toast 弹框深色古铜铭牌外框（9-slice，16×16，corner=5）。
     */
    public static final UiNineSlice TOAST_FRAME_BRONZE = nineSlice(132, 140, 16, 5);

    /**
     * Toast 弹框琥珀亮金庆贺外框（9-slice，16×16，corner=5）。
     */
    public static final UiNineSlice TOAST_FRAME_GOLD = nineSlice(150, 140, 16, 5);

    /**
     * Toast 弹框暗绯铜降阶警示外框（9-slice，16×16，corner=5）。
     */
    public static final UiNineSlice TOAST_FRAME_CRIMSON = nineSlice(168, 140, 16, 5);

    /**
     * Toast 弹框左侧深色内凹古铜图标底座槽（9-slice，16×16，corner=4）。
     */
    public static final UiNineSlice TOAST_ICON_SOCKET = nineSlice(186, 140, 16, 4);

    /**
     * Toast 弹框左侧金边内凹图标底座槽（9-slice，16×16，corner=4）。
     */
    public static final UiNineSlice TOAST_ICON_SOCKET_GOLD = nineSlice(204, 140, 16, 4);

    /**
     * Toast 弹框右上角剩余条数胶囊徽章底板（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice TOAST_COUNT_PILL = nineSlice(222, 142, 12, 3);

    /**
     * 右页书签常态底板（9-slice，22×22，corner=4；左缘贴书页直边，右端斜切收尖）。
     */
    public static final UiNineSlice BOOKMARK_NORMAL = nineSlice(132, 80, 22, 4);

    /**
     * 右页书签悬停/聚焦态底板（9-slice，22×22，corner=4）。
     */
    public static final UiNineSlice BOOKMARK_HOVER = nineSlice(156, 80, 22, 4);

    /**
     * 右页书签选中态底板（9-slice，22×22，corner=4；左缘不描边，与书页融合）。
     */
    public static final UiNineSlice BOOKMARK_SELECTED = nineSlice(180, 80, 22, 4);

    private static final UiSkinImages.Image PARCHMENT_NORMAL = nineSliceImage(132, 109);
    private static final UiSkinImages.Image PARCHMENT_HOVER = nineSliceImage(146, 109);
    private static final UiSkinImages.Image PARCHMENT_PRESSED = nineSliceImage(160, 109);
    private static final UiSkinImages.Image PARCHMENT_SELECTED = nineSliceImage(174, 109);
    private static final UiSkinImages.Image PARCHMENT_DISABLED = nineSliceImage(188, 109);

    private static final UiSkinImages.Image ACCENT_NORMAL = nineSliceImage(132, 123);
    private static final UiSkinImages.Image ACCENT_HOVER = nineSliceImage(146, 123);
    private static final UiSkinImages.Image ACCENT_PRESSED = nineSliceImage(160, 123);
    private static final UiSkinImages.Image ACCENT_DISABLED = nineSliceImage(174, 123);

    private static final UiSkinImages.Image QUIET_NORMAL = nineSliceImage(188, 123);

    static final UiSkinImages PARCHMENT_BUTTON_IMAGES = new UiSkinImages(
            PARCHMENT_NORMAL, PARCHMENT_HOVER, PARCHMENT_PRESSED,
            PARCHMENT_SELECTED, PARCHMENT_DISABLED, PARCHMENT_HOVER);

    static final UiSkinImages ACCENT_BUTTON_IMAGES = new UiSkinImages(
            ACCENT_NORMAL, ACCENT_HOVER, ACCENT_PRESSED,
            ACCENT_HOVER, ACCENT_DISABLED, ACCENT_HOVER);

    static final UiSkinImages QUIET_BUTTON_IMAGES = new UiSkinImages(
            QUIET_NORMAL, PARCHMENT_HOVER, PARCHMENT_PRESSED,
            PARCHMENT_SELECTED, PARCHMENT_DISABLED, PARCHMENT_HOVER);

    static final UiSkinImages PARCHMENT_DISABLED_IMAGES = new UiSkinImages(PARCHMENT_DISABLED);

    private static final UiIcon[] PAGE_PREV_ARROWS = {
            sprite(132, 33, 23, 13),
            sprite(132, 48, 23, 13),
            sprite(132, 63, 23, 13)
    };
    private static final UiIcon[] PAGE_NEXT_ARROWS = {
            sprite(157, 33, 23, 13),
            sprite(157, 48, 23, 13),
            sprite(157, 63, 23, 13)
    };

    private UiAtlas() {
    }

    /**
     * 获取指定 10×10 图集图标。
     */
    public static UiIcon icon(Icon icon) {
        return icon.sprite;
    }

    /**
     * 根据场景计算状态返回对应 12×12 状态角标；查询中、读取中与计算中阶段各自播放循环动画。
     */
    public static UiIcon statusBadge(Status status) {
        return switch (status) {
            case UNCOMPUTED -> STATUS_UNCOMPUTED_BADGE;
            case QUERYING -> STATUS_QUERYING_BADGE;
            case RETRIEVING -> STATUS_RETRIEVING_BADGE;
            case PENDING -> STATUS_PENDING_BADGE;
            case CACHED -> STATUS_CACHED_BADGE;
            case FAILED, QUERY_FAILED -> STATUS_FAILED_BADGE;
        };
    }

    // 复用单调时钟驱动精灵帧轮播，使所有 statusBadge 调用处无需额外维护计时器状态。
    private static UiIcon animatedBadge(UiIcon[] frames, long frameDurationMs) {
        long cycleMs = frameDurationMs * frames.length;
        return new UiIcon.Rendered(STATUS_BADGE_SIZE, STATUS_BADGE_SIZE, (graphics, bounds) -> {
            int index = (int) (Math.floorMod(Util.getMillis(), cycleMs) / frameDurationMs);
            frames[index].render(graphics, bounds.x(), bounds.y());
        });
    }

    /**
     * 获取右页底部 23×13 翻页箭头精灵。
     */
    public static UiIcon pageArrow(boolean forward, boolean disabled, boolean highlighted) {
        int index = disabled ? 2 : highlighted ? 1 : 0;
        return forward ? PAGE_NEXT_ARROWS[index] : PAGE_PREV_ARROWS[index];
    }

    /**
     * 获取书本左侧 24×20 阶梯标签底板精灵。
     */
    public static UiIcon sideTabPlate(SideTabKind kind, boolean highlighted) {
        return highlighted ? kind.hover : kind.normal;
    }

    private static UiIcon smallSprite(int u, int v) {
        return sprite(u, v, ICON_SIZE, ICON_SIZE);
    }

    private static UiIcon sprite(int u, int v, int width, int height) {
        return new UiIcon.Sprite(TEXTURE, u, v, width, height, ATLAS_WIDTH, ATLAS_HEIGHT);
    }

    private static UiSkinImages.Image nineSliceImage(int u, int v) {
        return UiSkinImages.Image.nineSlice(nineSlice(u, v, 12, 2));
    }

    private static UiNineSlice nineSlice(int u, int v, int size, int corner) {
        return new UiNineSlice(TEXTURE, u, v, size, corner, ATLAS_WIDTH, ATLAS_HEIGHT);
    }
}
