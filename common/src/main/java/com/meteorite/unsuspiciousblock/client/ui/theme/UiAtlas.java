package com.meteorite.unsuspiciousblock.client.ui.theme;

import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.Status;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiNineSlice;
import com.meteorite.meteosuikit.api.style.UiControlPainter;
import com.meteorite.meteosuikit.api.style.UiControlSkin;
import com.meteorite.meteosuikit.api.style.UiControlStyle;
import com.meteorite.meteosuikit.api.style.UiSkinImages;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.resources.ResourceLocation;

import java.util.EnumMap;
import java.util.Map;

/**
 * 全模组共享 UI 图标与控件皮肤图集注册表，统一从 {@code textures/gui/ui_atlas.png}（256×128 px）取样。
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
    public static final int ATLAS_HEIGHT = 128;

    /**
     * Zone 1 常规小图标单元格边长（像素）。
     */
    public static final int ICON_SIZE = 10;

    /**
     * Zone 1（10×10 网格）所有功能图标与行内状态标识的槽位定义。
     */
    public enum Icon {
        SEARCH(0, 0),
        CLOSE(1, 0),
        ARROW_UP(2, 0),
        ARROW_DOWN(3, 0),
        SHOW_LOCKED(4, 0),
        HIDE_LOCKED(5, 0),
        SORT_DEFAULT(6, 0),
        SORT_NAME(7, 0),
        SORT_ITEM_COUNT(8, 0),
        SORT_FAVORITE(9, 0),
        SORT_UNLOCK(10, 0),
        SORT_UPDATE_TIME(11, 0),

        BACK(0, 1),
        ENABLED(1, 1),
        CHECK(1, 1),
        DISABLED(2, 1),
        GEAR(4, 1),
        HELP(5, 1),
        PENCIL(6, 1),
        CLOCK(7, 1),
        BIOME(8, 1),
        DIMENSION(9, 1),
        TRASH_EMPTY(10, 1),
        TRASH_FULL(11, 1),

        SQUARE(0, 2),
        GROUP(1, 2),
        COPY(2, 2),
        EXPAND(3, 2),
        FIT(4, 2),
        PLUS(5, 2),
        MINUS(6, 2),
        PARAMS(7, 2),
        CALCULATE(8, 2),
        RECOMMEND(9, 2),
        CHEVRON_DOWN(10, 2),
        CHEVRON_UP(11, 2),

        TREE_COLLAPSED(0, 3),
        TREE_EXPANDED(1, 3),
        FAVORITE_BADGE(2, 3),
        CHILD_BADGE(3, 3),
        NOTE_BADGE(4, 3),
        NOTE_BADGE_HOVER(5, 3),
        CHECKBOX_UNCHECKED(6, 3),
        CHECKBOX_CHECKED(7, 3),
        BRANCH_ARROW(8, 3),
        HELP_CREAM(9, 3),
        DARK_TREE_COLLAPSED(10, 3),
        DARK_TREE_EXPANDED(11, 3),

        DARK_TRACKED(0, 4),
        DARK_UNTRACKED(1, 4),
        POTTERY_ENABLED(2, 4),
        POTTERY_DISABLED(3, 4),
        POTTERY_REDSTONE(4, 4),
        RESET(5, 4),
        PAN_LOCK(6, 4),
        PAN_UNLOCK(7, 4),
        POTTERY_LIGHTBOX_CLOSE(8, 4),
        POTTERY_LIGHTBOX_RESET(9, 4),
        POTTERY_LIGHTBOX_PLUS(10, 4),
        POTTERY_LIGHTBOX_MINUS(11, 4);

        private final int column;
        private final int row;

        Icon(int column, int row) {
            this.column = column;
            this.row = row;
        }

        /**
         * @return 在 Zone 1 网格中的列号（从 0 起）。
         */
        public int column() {
            return column;
        }

        /**
         * @return 在 Zone 1 网格中的行号（从 0 起）。
         */
        public int row() {
            return row;
        }
    }

    /**
     * 书本左侧阶梯标签底板种类。
     */
    public enum SideTabKind {
        MANAGEMENT(52),
        HELP(72);

        private final int atlasV;

        SideTabKind(int atlasV) {
            this.atlasV = atlasV;
        }
    }

    private static final Map<Icon, UiIcon> ICONS = buildIconMap();
    private static final UiIcon[] STATUS_BADGES = {
            sprite(128, 0, 12, 12),
            sprite(140, 0, 12, 12),
            sprite(152, 0, 12, 12),
            sprite(164, 0, 12, 12)
    };

    /**
     * 未知/未解锁物品与路径槽位的 16×16 占位图标。
     */
    public static final UiIcon UNKNOWN_ITEM = sprite(180, 0, 16, 16);

    /**
     * 同步玩家自身状态按钮专用 10×10 图标。
     */
    public static final UiIcon SYNC_PLAYER = sprite(0, 96, ICON_SIZE, ICON_SIZE);

    /**
     * 只读条件/门槛未满足（阻塞）状态 10×10 图标，区别于可点击复选框。
     */
    public static final UiIcon STATUS_BLOCKED = sprite(10, 96, ICON_SIZE, ICON_SIZE);

    /**
     * 幸运参数指示 10×10 图标。
     */
    public static final UiIcon LUCK_ICON = sprite(20, 96, ICON_SIZE, ICON_SIZE);

    /**
     * 三态场景条件「不限」状态 10×10 图标（羊皮纸方框 + 暖褐横杠）。
     */
    public static final UiIcon TRISTATE_UNSET = sprite(0, 112, ICON_SIZE, ICON_SIZE);

    /**
     * 三态场景条件「不满足」状态 10×10 图标（羊皮纸方框 + 朱红叉），与互斥锁定区分。
     */
    public static final UiIcon TRISTATE_FALSE = sprite(10, 112, ICON_SIZE, ICON_SIZE);

    /**
     * 模组联动开关「已计入」状态 10×10 拨动图标。
     */
    public static final UiIcon TOGGLE_ON = sprite(20, 112, ICON_SIZE, ICON_SIZE);

    /**
     * 模组联动开关「已排除」状态 10×10 拨动图标。
     */
    public static final UiIcon TOGGLE_OFF = sprite(30, 112, ICON_SIZE, ICON_SIZE);

    /**
     * 环境范围单选「已选中」10×10 圆点图标。
     */
    public static final UiIcon RADIO_SELECTED = sprite(40, 112, ICON_SIZE, ICON_SIZE);

    /**
     * 环境范围单选「未选中」10×10 圆环图标。
     */
    public static final UiIcon RADIO_UNSELECTED = sprite(50, 112, ICON_SIZE, ICON_SIZE);

    /**
     * 场景分支「随机触发」状态 10×10 骰子图标。
     */
    public static final UiIcon CHANCE_DICE = sprite(60, 112, ICON_SIZE, ICON_SIZE);

    /** 暗底 Tooltip：产出概率 / 随机触发（琥珀金骰子，10×10）。 */
    public static final UiIcon TT_CHANCE = sprite(70, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：累计获得数量（暖金宝囊，10×10）。 */
    public static final UiIcon TT_COUNT = sprite(80, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：单次掉落数量（双层叠块，10×10）。 */
    public static final UiIcon TT_STACK = sprite(90, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：维度条件（紫色传送门框，10×10）。 */
    public static final UiIcon TT_DIMENSION = sprite(100, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：生物群系条件（嫩绿小树，10×10）。 */
    public static final UiIcon TT_BIOME = sprite(110, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：结构条件（砂石遗迹拱门，10×10）。 */
    public static final UiIcon TT_STRUCTURE = sprite(120, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：玩家触发 / 击杀条件（冰青玩家剪影，10×10）。 */
    public static final UiIcon TT_PLAYER = sprite(130, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：工具要求（银蓝像素镐，10×10）。 */
    public static final UiIcon TT_TOOL = sprite(140, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：附魔要求 / 附魔效果（亮紫附魔书，10×10）。 */
    public static final UiIcon TT_ENCHANT = sprite(150, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：天气要求（晴雨云滴，10×10）。 */
    public static final UiIcon TT_WEATHER = sprite(160, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：时间段要求（暖阳时钟，10×10）。 */
    public static final UiIcon TT_TIME = sprite(170, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：幸运增率 / 幸运门槛（四叶草上升，10×10）。 */
    public static final UiIcon TT_LUCK_UP = sprite(180, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：幸运降率（四叶草下降，10×10）。 */
    public static final UiIcon TT_LUCK_DOWN = sprite(190, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：模组联动来源（湖青拼图块，10×10）。 */
    public static final UiIcon TT_MOD = sprite(200, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：模组特殊 / 未知规则（亮金星辉，10×10）。 */
    public static final UiIcon TT_SPECIAL = sprite(210, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：生成效果（亮紫药瓶，10×10）。 */
    public static final UiIcon TT_EFFECT = sprite(220, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：通用位置 / 坐标 / 光照条件（浅金指南针，10×10）。 */
    public static final UiIcon TT_LOCATION = sprite(230, 112, ICON_SIZE, ICON_SIZE);
    /** 暗底 Tooltip：宽屏灯箱引导（琥珀展开框，10×10）。 */
    public static final UiIcon TT_LIGHTBOX = sprite(240, 112, ICON_SIZE, ICON_SIZE);

    /**
     * 猫之恩惠 HUD 专用可染色中性猫爪图标（16×16）。
     */
    public static final UiIcon CAT_FAVOR_HUD = sprite(196, 0, 16, 16);

    /**
     * 欢迎页 GitHub 外链 16×16 像素图标。
     */
    public static final UiIcon EXTERNAL_GITHUB = sprite(128, 18, 16, 16);

    /**
     * 欢迎页 CurseForge 外链 16×16 像素图标。
     */
    public static final UiIcon EXTERNAL_CURSEFORGE = sprite(144, 18, 16, 16);

    /**
     * 欢迎页 Modrinth 外链 16×16 像素图标。
     */
    public static final UiIcon EXTERNAL_MODRINTH = sprite(160, 18, 16, 16);

    /**
     * 通用柔和圆角指标药丸 / 卡片底板（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice STAT_PILL = new UiNineSlice(
            TEXTURE, 152, 64, 12, 3, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * 轻量浅底圆角卡片底板（用于空状态、详情底衬，9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice STAT_PILL_SUBTLE = new UiNineSlice(
            TEXTURE, 164, 64, 12, 3, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * 场景页「当前可获得」分组圆角胶囊底板（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice SECTION_PILL_AVAILABLE = new UiNineSlice(
            TEXTURE, 32, 96, 12, 3, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * 场景页「需调整条件」分组圆角胶囊底板（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice SECTION_PILL_BLOCKED = new UiNineSlice(
            TEXTURE, 44, 96, 12, 3, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * 拟物内凹物品插槽底框（9-slice，12×12，corner=2）。
     */
    public static final UiNineSlice SLOT_INSET = new UiNineSlice(
            TEXTURE, 176, 64, 12, 2, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * 拟物内凹物品插槽悬停高亮态底框（9-slice，12×12，corner=2）。
     */
    public static final UiNineSlice SLOT_INSET_HOVER = new UiNineSlice(
            TEXTURE, 188, 64, 12, 2, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * 欢迎页分类九宫格圆角卡片常态（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice CATEGORY_CARD_NORMAL = new UiNineSlice(
            TEXTURE, 116, 76, 12, 3, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * 欢迎页分类九宫格圆角卡片悬停态（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice CATEGORY_CARD_HOVER = new UiNineSlice(
            TEXTURE, 128, 76, 12, 3, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * 欢迎页分类九宫格圆角卡片选中态（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice CATEGORY_CARD_SELECTED = new UiNineSlice(
            TEXTURE, 140, 76, 12, 3, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * Toast 弹框深色古铜铭牌外框（9-slice，16×16，corner=5）。
     */
    public static final UiNineSlice TOAST_FRAME_BRONZE = new UiNineSlice(
            TEXTURE, 64, 96, 16, 5, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * Toast 弹框琥珀亮金庆贺外框（9-slice，16×16，corner=5）。
     */
    public static final UiNineSlice TOAST_FRAME_GOLD = new UiNineSlice(
            TEXTURE, 80, 96, 16, 5, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * Toast 弹框暗绯铜降阶警示外框（9-slice，16×16，corner=5）。
     */
    public static final UiNineSlice TOAST_FRAME_CRIMSON = new UiNineSlice(
            TEXTURE, 96, 96, 16, 5, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * Toast 弹框左侧深色内凹古铜图标底座槽（9-slice，16×16，corner=4）。
     */
    public static final UiNineSlice TOAST_ICON_SOCKET = new UiNineSlice(
            TEXTURE, 112, 96, 16, 4, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * Toast 弹框左侧金边内凹图标底座槽（9-slice，16×16，corner=4）。
     */
    public static final UiNineSlice TOAST_ICON_SOCKET_GOLD = new UiNineSlice(
            TEXTURE, 128, 96, 16, 4, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * Toast 弹框右上角剩余条数胶囊徽章底板（9-slice，12×12，corner=3）。
     */
    public static final UiNineSlice TOAST_COUNT_PILL = new UiNineSlice(
            TEXTURE, 144, 96, 12, 3, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * 右页书签常态底板（9-slice，22×22，corner=4；左缘贴书页直边，右端斜切收尖）。
     */
    public static final UiNineSlice BOOKMARK_NORMAL = new UiNineSlice(
            TEXTURE, 212, 0, 22, 4, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * 右页书签悬停/聚焦态底板（9-slice，22×22，corner=4）。
     */
    public static final UiNineSlice BOOKMARK_HOVER = new UiNineSlice(
            TEXTURE, 212, 22, 22, 4, ATLAS_WIDTH, ATLAS_HEIGHT);

    /**
     * 右页书签选中态底板（9-slice，22×22，corner=4；左缘不描边，与书页融合）。
     */
    public static final UiNineSlice BOOKMARK_SELECTED = new UiNineSlice(
            TEXTURE, 212, 44, 22, 4, ATLAS_WIDTH, ATLAS_HEIGHT);

    private static final UiSkinImages.Image PARCHMENT_NORMAL = nineSliceImage(104, 52);
    private static final UiSkinImages.Image PARCHMENT_HOVER = nineSliceImage(116, 52);
    private static final UiSkinImages.Image PARCHMENT_PRESSED = nineSliceImage(128, 52);
    private static final UiSkinImages.Image PARCHMENT_SELECTED = nineSliceImage(140, 52);
    private static final UiSkinImages.Image PARCHMENT_DISABLED = nineSliceImage(152, 52);

    private static final UiSkinImages.Image ACCENT_NORMAL = nineSliceImage(104, 64);
    private static final UiSkinImages.Image ACCENT_HOVER = nineSliceImage(116, 64);
    private static final UiSkinImages.Image ACCENT_PRESSED = nineSliceImage(128, 64);
    private static final UiSkinImages.Image ACCENT_DISABLED = nineSliceImage(140, 64);

    private static final UiSkinImages.Image QUIET_NORMAL = nineSliceImage(104, 76);

    private static final UiControlStyle READOUT_STYLE = new UiControlStyle(
            0, 0, 0, 0, 0,
            UiControlStyle.PARCHMENT.focusOutline(),
            UiControlStyle.PARCHMENT.scrollbarTrack(),
            UiControlStyle.PARCHMENT.scrollbarThumb());

    private static final UiControlSkin BASE_BODY_SKIN = new UiControlSkin(
            UiControlStyle.PARCHMENT,
            UiControlPainter.FILL,
            UiTextScheme.PARCHMENT.body(),
            UiTextScheme.PARCHMENT.hint());

    private static final UiControlSkin BASE_TITLE_SKIN = new UiControlSkin(
            UiControlStyle.PARCHMENT,
            UiControlPainter.FILL,
            UiTextScheme.PARCHMENT.title(),
            UiTextScheme.PARCHMENT.hint());

    /**
     * 常规羊皮纸按钮 9-slice 皮肤（用于工具栏、目录、返回及一般浮层按钮）。
     */
    public static final UiControlSkin PARCHMENT_BUTTON_SKIN = new UiSkinImages(
            PARCHMENT_NORMAL, PARCHMENT_HOVER, PARCHMENT_PRESSED,
            PARCHMENT_SELECTED, PARCHMENT_DISABLED, PARCHMENT_HOVER
    ).control(BASE_BODY_SKIN);

    /**
     * 铜金强调按钮 9-slice 皮肤（用于开始模拟、保存并计算等主路径操作）。
     */
    public static final UiControlSkin ACCENT_BUTTON_SKIN = new UiSkinImages(
            ACCENT_NORMAL, ACCENT_HOVER, ACCENT_PRESSED,
            ACCENT_HOVER, ACCENT_DISABLED, ACCENT_HOVER
    ).control(BASE_TITLE_SKIN);

    /**
     * 轻量内嵌按钮 9-slice 皮肤（用于页内下拉标题与复制坐标按钮）。
     */
    public static final UiControlSkin QUIET_BUTTON_SKIN = new UiSkinImages(
            QUIET_NORMAL, PARCHMENT_HOVER, PARCHMENT_PRESSED,
            PARCHMENT_SELECTED, PARCHMENT_DISABLED, PARCHMENT_HOVER
    ).control(BASE_BODY_SKIN);

    /**
     * 禁用态羊皮纸按钮 9-slice 皮肤。
     */
    public static final UiControlSkin PARCHMENT_DISABLED_SKIN = new UiSkinImages(
            PARCHMENT_DISABLED
    ).control(BASE_BODY_SKIN);

    /**
     * 透明只读标签皮肤（用于场景页只读数值与小节标题）。
     */
    public static final UiControlSkin READOUT_SKIN = new UiControlSkin(
            READOUT_STYLE, UiControlPainter.FILL,
            UiTextScheme.PARCHMENT.body(), UiTextScheme.PARCHMENT.hint());

    private static final UiIcon[] PAGE_PREV_ARROWS = {
            sprite(0, 52, 23, 13),
            sprite(0, 65, 23, 13),
            sprite(0, 78, 23, 13)
    };
    private static final UiIcon[] PAGE_NEXT_ARROWS = {
            sprite(23, 52, 23, 13),
            sprite(23, 65, 23, 13),
            sprite(23, 78, 23, 13)
    };
    private static final UiIcon[][] SIDE_TAB_PLATES = {
            {sprite(50, SideTabKind.MANAGEMENT.atlasV, 24, 20), sprite(74, SideTabKind.MANAGEMENT.atlasV, 24, 20)},
            {sprite(50, SideTabKind.HELP.atlasV, 24, 20), sprite(74, SideTabKind.HELP.atlasV, 24, 20)}
    };

    private UiAtlas() {
    }

    /**
     * 获取指定 10×10 图集图标。
     */
    public static UiIcon icon(Icon icon) {
        return ICONS.get(icon);
    }

    /**
     * 根据场景计算状态返回对应 12×12 状态角标。
     */
    public static UiIcon statusBadge(Status status) {
        int slot = switch (status) {
            case UNCOMPUTED -> 0;
            case PENDING, QUERYING, RETRIEVING -> 1;
            case CACHED -> 2;
            case FAILED, QUERY_FAILED -> 3;
        };
        return STATUS_BADGES[slot];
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
        return SIDE_TAB_PLATES[kind.ordinal()][highlighted ? 1 : 0];
    }

    private static Map<Icon, UiIcon> buildIconMap() {
        EnumMap<Icon, UiIcon> map = new EnumMap<>(Icon.class);
        for (Icon icon : Icon.values()) {
            map.put(icon, sprite(icon.column * ICON_SIZE, icon.row * ICON_SIZE, ICON_SIZE, ICON_SIZE));
        }
        return Map.copyOf(map);
    }

    private static UiIcon sprite(int u, int v, int width, int height) {
        return new UiIcon.Sprite(TEXTURE, u, v, width, height, ATLAS_WIDTH, ATLAS_HEIGHT);
    }

    private static UiSkinImages.Image nineSliceImage(int u, int v) {
        return UiSkinImages.Image.nineSlice(new UiNineSlice(TEXTURE, u, v, 12, 2, ATLAS_WIDTH, ATLAS_HEIGHT));
    }
}
