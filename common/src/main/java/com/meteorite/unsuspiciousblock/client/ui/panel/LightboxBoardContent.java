package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiLightbox;
import com.meteorite.meteosuikit.api.control.UiScrollView;
import com.meteorite.meteosuikit.api.control.UiStatefulTarget;
import com.meteorite.meteosuikit.api.control.UiTextInput;
import com.meteorite.meteosuikit.api.control.UiWidgetShell;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.geometry.UiTransform;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.input.UiFocusState;
import com.meteorite.meteosuikit.api.input.UiFocusTarget;
import com.meteorite.meteosuikit.api.input.UiInputContext;
import com.meteorite.meteosuikit.api.input.UiInteractionSession;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiLayoutNode;
import com.meteorite.meteosuikit.api.layout.UiLayoutSource;
import com.meteorite.meteosuikit.api.render.UiPixelShapes;
import com.meteorite.meteosuikit.api.render.UiRenderLayers;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 考古笔记宽屏交互灯箱画布基座。
 *
 * <p>默认以 100% 清晰字号打开并采用五档缩放（50% / 75% / 100% / 150% / 200%）；
 * 通过 4px 拖拽位移阈值在同一画布内无缝兼顾「拖拽平移」与「短按配对交互」，
 * 并在内容超出视口高度时提供可拖动的纵向滚动条。</p>
 */
abstract class LightboxBoardContent implements UiLightbox.Content, UiStatefulTarget, UiLayoutSource {
    private static final double DRAG_THRESHOLD_PX = 4.0;
    private static final int WHEEL_SCROLL_STEP = 24;
    private static final int SCROLLBAR_WIDTH = 4;
    private static final int SCROLLBAR_MARGIN = 2;
    private static final int SCROLLBAR_MIN_THUMB_HEIGHT = 14;
    private static final int SCROLLBAR_MIN_VIEWPORT_HEIGHT = 20;
    private static final double SCROLLBAR_MIN_OVERFLOW = 2.0;
    private static final double SCROLLBAR_MIN_THUMB_RATIO = 0.08;
    private static final int SCROLLBAR_TRACK = 0x608B6914;
    private static final int SCROLLBAR_THUMB = 0xF08B6914;
    private static final int SCROLL_EDGE_LINE = 0x608B6914;
    private static final int SCROLL_EDGE_SHADOW = 0x2A6B4E24;

    protected record Hotspot(
            String id,
            UiRect rect,
            @Nullable UiRichTooltipSpec tooltip,
            @Nullable UiAction action,
            @Nullable UiAction secondaryAction,
            @Nullable UiTextInput editor
    ) {
        protected Hotspot {
            Objects.requireNonNull(id);
            Objects.requireNonNull(rect);
        }

        boolean actionable() {
            return editor != null || action != null || secondaryAction != null;
        }

        @Nullable UiAction action(int button) {
            return button == GLFW.GLFW_MOUSE_BUTTON_RIGHT ? secondaryAction : action;
        }
    }

    private record FocusRequest(String id, Component missing) {}

    /** 每次重排只更新热点数据，让 UI Kit 跨缩放与语言切换保留同一焦点对象。 */
    private final class BoardTarget implements UiFocusTarget {
        private final UiFocusState state;
        private Hotspot spot;

        BoardTarget(Hotspot spot) {
            this.spot = spot;
            state = spot.editor() == null ? new UiFocusState() : spot.editor().focusState();
        }

        @Override public UiFocusState focusState() { return state; }
        @Override public UiRect bounds() { return screenBounds(spot); }
        @Override public Component accessibleName() { return label(spot); }
        @Override public boolean canFocus() { return LightboxBoardContent.this.canFocus(); }
        @Override public boolean acceptsTextInput() { return spot.editor() != null; }

        @Override
        public void focusChanged(boolean focused) {
            if (spot.editor() != null) {
                spot.editor().focusChanged(focused);
            }
            if (focused) {
                selected = this;
                if (isFocusVisible()) reveal(this);
            } else if (selected == this) {
                selected = null;
            }
        }

        @Override
        public boolean activate() {
            if (!canFocus() || spot.action() == null) return false;
            spot.action().run();
            return true;
        }
    }

    private record VerticalScrollbar(UiRect track, int thumbHeight, double thumbTop) {
        int travel() {
            return track.height() - thumbHeight;
        }

        int renderedThumbTop() {
            return (int) Math.round(thumbTop);
        }
    }

    private final UiWidgetShell shell = new UiWidgetShell(this, this::endInteraction);
    private final UiTransform transform = UiTransform.ofScales(0.5, 0.75, 1.0, 1.5, 2.0);
    private final UiScrollView verticalScroll = new UiScrollView();
    private final Component accessibleTitle;
    private final List<Hotspot> hotspots = new ArrayList<>();

    private Map<String, BoardTarget> targets = Map.of();
    private long focusRevision;
    private @Nullable BoardTarget selected;
    private @Nullable FocusRequest focusRequest;
    private int boardWidth = 1;
    private int boardHeight = 1;
    private boolean layoutDirty = true;
    private boolean panLocked;
    private int pressedButton = -1;
    private boolean dragged;
    private double dragDistance;
    private boolean draggingScrollbar;
    private double scrollbarGrabOffset;
    private double scrollTopPanY;
    private double scrollBottomPanY;
    private boolean retainPositionOnFit;
    @Nullable
    private String pressedHotspotId;
    @Nullable
    private UiInteractionSession session;

    protected LightboxBoardContent(Component accessibleTitle) {
        this.accessibleTitle = Objects.requireNonNull(accessibleTitle);
    }

    /** 标记业务布局失效，下一帧重新排布卡片与热点。 */
    protected final void invalidateBoard() {
        layoutDirty = true;
    }

    /** 检查是否需要因快照、语言、视口宽度或字体变化而重建布局。 */
    protected abstract boolean needsRebuild(Font font, UiRect viewport);

    /** 在逻辑内容坐标系中完成所有卡片与热点的排版，并通过 {@link #finishLayout} 提交总尺寸。 */
    protected abstract void rebuildBoard(Font font, UiRect viewport);

    /** 在已推入缩放/平移矩阵的内容坐标系中绘制看板元素。 */
    protected abstract void renderBoard(GuiGraphics graphics, Font font, double localMouseX, double localMouseY,
                                        boolean pointerInside, @Nullable String hoveredId, @Nullable String pressedId);

    /** 子类在 {@link #rebuildBoard} 内登记可悬停或可点击热点（后登记者命中优先级更高）。 */
    protected final void registerHotspot(String id, UiRect rect,
                                         @Nullable UiRichTooltipSpec tooltip, @Nullable UiAction action) {
        registerHotspot(id, rect, tooltip, action, null);
    }

    /** 登记同一热点的主键动作与可选右键短按动作。 */
    protected final void registerHotspot(String id, UiRect rect, @Nullable UiRichTooltipSpec tooltip,
                                         @Nullable UiAction action, @Nullable UiAction secondaryAction) {
        hotspots.add(new Hotspot(id, rect, tooltip, action, secondaryAction, null));
    }

    /** 编辑框与前置图标共用一个焦点位置，框内指针交由文本控件捕获。 */
    protected final void registerTextInput(String id, UiRect rect, UiRichTooltipSpec tooltip, UiTextInput editor) {
        hotspots.add(new Hotspot(id, rect, tooltip, null, null, editor));
    }

    /** 只读归因行与操作热点共享键盘导航。 */
    protected boolean readOnlyStop(String id) {
        return false;
    }

    protected final void focusHotspot(String id, Component missing) {
        focusRequest = new FocusRequest(id, missing);
    }

    @Override
    public List<UiFocusTarget> focusTargets() {
        return targets.isEmpty() ? List.of(this) : List.copyOf(targets.values());
    }

    @Override
    public long focusRevision() {
        return focusRevision;
    }

    private void syncTargets() {
        var next = new LinkedHashMap<String, BoardTarget>();
        for (var spot : hotspots) {
            if (!spot.actionable() && !readOnlyStop(spot.id())) {
                continue;
            }
            var target = targets.get(spot.id());
            if (target == null || target.spot.editor() != spot.editor()) {
                target = new BoardTarget(spot);
            }
            target.spot = spot;
            next.put(spot.id(), target);
        }
        targets = next;
        focusRevision++;
        if (selected != null && selected.isFocusVisible() && targets.containsValue(selected)) reveal(selected);
    }

    private void applyFocusRequest() {
        var request = focusRequest;
        if (request == null) return;
        var scope = focusState().scope();
        if (scope == null) return;
        scope.refreshFocus();
        focusRequest = null;
        var target = targets.get(request.id());
        if (target == null || !target.focusState().request()) {
            Minecraft.getInstance().gui.setOverlayMessage(request.missing(), false);
            return;
        }
        reveal(target);
    }

    private void reveal(BoardTarget target) {
        stopVerticalScroll();
        UiRect rect = target.bounds();
        UiRect viewport = bounds();
        int dx = revealDelta(rect.x(), rect.right(), viewport.x(), viewport.right() - SCROLLBAR_WIDTH);
        int dy = revealDelta(rect.y(), rect.bottom(), viewport.y(), viewport.bottom());
        transform.panBy(dx, dy);
        clampVerticalScroll();
    }

    private static int revealDelta(int start, int end, int min, int max) {
        if (start < min || end - start > max - min) return min - start;
        return Math.min(0, max - end);
    }

    private @Nullable UiTextInput focusedEditor() {
        return selected == null ? null : selected.spot.editor();
    }

    /** 返回是否已处理当前视图的 Esc，供覆盖层决定是否退出。 */
    protected boolean handleEscape() {
        return false;
    }

    /** 同一灯箱切回此画布时保留视口，跳过外壳安排的一次 fit。 */
    final void retainPositionOnNextFit() {
        retainPositionOnFit = true;
    }

    /** 筛选缩短正文后，将视口移回正文的有效纵向范围。 */
    protected final void clampVerticalScroll() {
        setVerticalPan(Math.clamp(transform.panY(), minPanY(), 0));
        syncVerticalScroll();
    }

    /** 子类在 {@link #rebuildBoard} 结尾提交画布逻辑总宽高。 */
    protected final void finishLayout(int width, int height) {
        boardWidth = Math.max(1, width);
        int nextHeight = Math.max(1, height);
        if (boardHeight == nextHeight) return;
        boardHeight = nextHeight;
        syncVerticalScroll();
    }

    private void ensureLayout(Font font) {
        UiRect viewport = bounds();
        if (viewport.width() <= 0 || viewport.height() <= 0) {
            return;
        }
        if (layoutDirty || needsRebuild(font, viewport)) {
            layoutDirty = false;
            hotspots.clear();
            rebuildBoard(font, viewport);
            syncTargets();
        }
    }

    @Override
    public int contentWidth() {
        return boardWidth;
    }

    @Override
    public int contentHeight() {
        return boardHeight;
    }

    @Override
    public void setViewport(UiRect viewport) {
        if (bounds().equals(viewport)) {
            return;
        }
        shell.setBounds(viewport.x(), viewport.y(), viewport.width(), viewport.height());
        transform.setViewport(viewport.x(), viewport.y(), viewport.width(), viewport.height());
        verticalScroll.setViewport(viewport.x(), viewport.y(), viewport.width(), viewport.height());
        syncVerticalScroll();
        layoutDirty = true;
    }

    @Override
    public void setBounds(int x, int y, int width, int height) {
        setViewport(new UiRect(x, y, Math.max(0, width), Math.max(0, height)));
    }

    @Override
    public UiRect bounds() {
        return shell.bounds();
    }

    @Override
    public boolean isEnabled() {
        return shell.isEnabled();
    }

    @Override
    public boolean isVisible() {
        return shell.isVisible();
    }

    @Override
    public UiStatefulTarget setEnabled(boolean value) {
        shell.setEnabled(value);
        return this;
    }

    @Override
    public UiStatefulTarget setVisible(boolean value) {
        shell.setVisible(value);
        return this;
    }

    @Override
    public void setLayoutKey(String key) {
        shell.setLayoutKey(key);
    }

    @Override
    public void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        if (!isVisible()) {
            return;
        }
        ensureLayout(font);
        applyFocusRequest();
        UiRect viewport = bounds();
        VerticalScrollbar scrollbar = verticalScrollbar(viewport);
        boolean inside = viewport.contains(pointer.x(), pointer.y())
                && (scrollbar == null || !scrollbar.track().contains(pointer.x(), pointer.y()));
        double localX = transform.toLocalX(pointer.x());
        double localY = transform.toLocalY(pointer.y());
        Hotspot hovered = inside ? findHotspot(localX, localY) : null;
        String hoveredId = hovered != null ? hovered.id() : null;
        String activePressed = !dragged ? pressedHotspotId : null;

        UiRenderLayers.enableScissor(graphics, viewport);
        transform.push(graphics);
        try {
            renderBoard(graphics, font, localX, localY, inside, hoveredId, activePressed);
            if (selected != null && !selected.acceptsTextInput()
                    && (selected.isFocusVisible() || readOnlyStop(selected.spot.id()))) {
                UiPixelShapes.drawRoundedOutline(graphics, selected.spot.rect(), UnsuspiciousUiTheme.PARCHMENT.textScheme().accent());
            }
        } finally {
            graphics.pose().popPose();
            UiRenderLayers.disableScissor(graphics);
        }

        renderScrollEdgeCues(graphics, viewport);
        if (scrollbar != null) {
            UiRect track = scrollbar.track();
            int thumbTop = scrollbar.renderedThumbTop();
            graphics.fill(track.x(), track.y(), track.right(), track.bottom(), SCROLLBAR_TRACK);
            graphics.fill(track.x(), thumbTop, track.right(), thumbTop + scrollbar.thumbHeight(), SCROLLBAR_THUMB);
        }
    }

    /** 上下仍有未显示内容时，在视口边缘绘出柔和纸面裁切细线提示可滚动方向。 */
    private void renderScrollEdgeCues(GuiGraphics graphics, UiRect viewport) {
        if (viewport.width() < 24 || viewport.height() < 20) {
            return;
        }
        int left = viewport.x() + 2;
        int right = viewport.right() - SCROLLBAR_WIDTH - SCROLLBAR_MARGIN - 4;
        if (right <= left) {
            return;
        }
        if (transform.panY() < -1.0) {
            graphics.fill(left, viewport.y(), right, viewport.y() + 1, SCROLL_EDGE_LINE);
            graphics.fill(left, viewport.y() + 1, right, viewport.y() + 3, SCROLL_EDGE_SHADOW);
        }
        if (transform.panY() > minPanY() + 1.0) {
            graphics.fill(left, viewport.bottom() - 3, right, viewport.bottom() - 1, SCROLL_EDGE_SHADOW);
            graphics.fill(left, viewport.bottom() - 1, right, viewport.bottom(), SCROLL_EDGE_LINE);
        }
    }

    private @Nullable VerticalScrollbar verticalScrollbar(UiRect viewport) {
        double scaledHeight = boardHeight * transform.scale();
        if (scaledHeight <= viewport.height() + SCROLLBAR_MIN_OVERFLOW
                || viewport.height() < SCROLLBAR_MIN_VIEWPORT_HEIGHT
                || viewport.width() < SCROLLBAR_WIDTH + SCROLLBAR_MARGIN) {
            return null;
        }
        UiRect track = new UiRect(viewport.right() - SCROLLBAR_WIDTH - SCROLLBAR_MARGIN,
                viewport.y() + SCROLLBAR_MARGIN, SCROLLBAR_WIDTH, viewport.height() - SCROLLBAR_MARGIN * 2);
        double visibleRatio = Math.max(SCROLLBAR_MIN_THUMB_RATIO, viewport.height() / scaledHeight);
        int thumbHeight = Math.clamp((int) Math.round(track.height() * visibleRatio),
                SCROLLBAR_MIN_THUMB_HEIGHT, track.height() - 1);
        double progress = Math.clamp(transform.panY() / minPanY(), 0.0, 1.0);
        return new VerticalScrollbar(track, thumbHeight, track.y() + (track.height() - thumbHeight) * progress);
    }

    private void dragScrollbar(VerticalScrollbar scrollbar, double pointerY) {
        double progress = (pointerY - scrollbarGrabOffset - scrollbar.track().y()) / scrollbar.travel();
        setVerticalPan(minPanY() * Math.clamp(progress, 0.0, 1.0));
        syncVerticalScroll();
    }

    /** 灯箱的滚轮入口，Ctrl 缩放，Alt 横移，普通滚轮纵向滚动。 */
    @Override
    public boolean zoom(double amount, double anchorX, double anchorY) {
        if (!canFocus() || amount == 0) {
            return false;
        }
        long window = Minecraft.getInstance().getWindow().getWindow();
        boolean ctrlDown = InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL)
                || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_CONTROL);
        if (ctrlDown) {
            return zoomAt((int) Math.signum(amount), anchorX, anchorY);
        }
        boolean altDown = InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_ALT)
                || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_ALT);
        double step = amount * WHEEL_SCROLL_STEP;
        if (altDown) {
            double previousPanX = transform.panX();
            transform.panBy(step, 0);
            return previousPanX != transform.panX();
        }
        return scrollVertically(step);
    }

    @Override
    public boolean zoomBy(int direction) {
        if (!canFocus() || direction == 0) {
            return false;
        }
        double centerX = bounds().x() + bounds().width() / 2.0;
        double centerY = bounds().y() + bounds().height() / 2.0;
        return zoomAt(direction, centerX, centerY);
    }

    private boolean zoomAt(int direction, double anchorX, double anchorY) {
        int previous = transform.zoomIndex();
        transform.zoomBy(direction, anchorX, anchorY);
        if (previous == transform.zoomIndex()) return false;
        syncVerticalScroll();
        return true;
    }

    /** 默认恢复 100% 清晰字号并将视口复位到顶部起点，绝不压成 50% 蚂蚁字。 */
    @Override
    public void fit() {
        if (retainPositionOnFit) {
            retainPositionOnFit = false;
        } else {
            transform.reset();
        }
        syncVerticalScroll();
    }

    @Override
    public void setPanLocked(boolean panLocked) {
        this.panLocked = panLocked;
    }

    @Override
    public boolean panBy(double screenDx, double screenDy) {
        return draggingScrollbar || handleDrag(screenDx, screenDy);
    }

    @Override
    public boolean mousePressed(UiInputContext context) {
        int button = context.button();
        boolean primary = button == GLFW.GLFW_MOUSE_BUTTON_LEFT;
        if (!canFocus() || pressedButton != -1 || !primary && button != GLFW.GLFW_MOUSE_BUTTON_RIGHT
                || !bounds().contains(context.pointerX(), context.pointerY())) {
            return false;
        }
        if (primary && context.hit() != null && context.hit().focus() instanceof UiTextInput editor) {
            stopVerticalScroll();
            return context.scope().interaction().pressTransformed(context, transform, editor);
        }
        var focused = focusedEditor();
        if (primary && focused != null) {
            focused.focusState().clear();
        }
        VerticalScrollbar scrollbar = verticalScrollbar(bounds());
        double y = context.pointerY();
        if (scrollbar != null && scrollbar.track().contains(context.pointerX(), y)) {
            if (!primary) {
                return false;
            }
            stopVerticalScroll();
            draggingScrollbar = true;
            int thumbTop = scrollbar.renderedThumbTop();
            if (y >= thumbTop && y < thumbTop + scrollbar.thumbHeight()) {
                // 保留未取整的抓取偏移，避免第一次拖动时正文跳动。
                scrollbarGrabOffset = y - scrollbar.thumbTop();
            } else {
                scrollbarGrabOffset = scrollbar.thumbHeight() / 2.0;
                dragScrollbar(scrollbar, y);
            }
        } else {
            double localX = transform.toLocalX(context.pointerX());
            double localY = transform.toLocalY(y);
            Hotspot hit = findActionHotspot(localX, localY, button);
            if (!primary && hit == null) {
                return false;
            }
            stopVerticalScroll();
            pressedHotspotId = hit != null ? hit.id() : null;
        }
        pressedButton = button;
        dragged = false;
        dragDistance = 0.0;
        session = context.scope().interaction();
        session.begin(this, UiInteractionSession.Source.POINTER, button);
        return true;
    }

    @Override
    public boolean mouseDragged(UiInputContext context, double dx, double dy) {
        if (draggingScrollbar) {
            VerticalScrollbar scrollbar = verticalScrollbar(bounds());
            if (scrollbar != null) {
                dragScrollbar(scrollbar, context.pointerY());
            }
            return true;
        }
        return handleDrag(dx, dy);
    }

    private boolean handleDrag(double screenDx, double screenDy) {
        if (!canFocus() || pressedButton == -1) {
            return false;
        }
        dragDistance += Math.hypot(screenDx, screenDy);
        if (dragDistance > DRAG_THRESHOLD_PX) {
            dragged = true;
            pressedHotspotId = null;
        }
        if (panLocked || pressedButton == GLFW.GLFW_MOUSE_BUTTON_RIGHT || !dragged) {
            return panLocked || pressedButton == GLFW.GLFW_MOUSE_BUTTON_RIGHT;
        }
        transform.panBy(screenDx, screenDy);
        syncVerticalScroll();
        return true;
    }

    @Override
    public boolean mouseReleased(UiInputContext context) {
        int button = context.button();
        if (!canFocus() || pressedButton == -1 || button != pressedButton) {
            return false;
        }
        boolean wasDraggingScrollbar = draggingScrollbar;
        boolean wasDragged = dragged;
        String pendingId = pressedHotspotId;
        clearPointerState();
        if (wasDraggingScrollbar) {
            return true;
        }
        if (wasDragged || pendingId == null || !bounds().contains(context.pointerX(), context.pointerY())) {
            return false;
        }
        double localX = transform.toLocalX(context.pointerX());
        double localY = transform.toLocalY(context.pointerY());
        Hotspot released = findActionHotspot(localX, localY, button);
        if (released != null && released.id().equals(pendingId)) {
            UiAction action = released.action(button);
            if (action != null) {
                action.run();
                return true;
            }
        }
        return false;
    }

    @Override
    public void interactionEnded(UiInteractionSession.EndReason reason) {
        clearPointerState();
        session = null;
    }

    @Override
    public void scopeExited(UiInteractionSession.EndReason reason) {
        verticalScroll.scopeExited(reason);
    }

    private void endInteraction(UiInteractionSession.EndReason reason) {
        if (session != null) {
            session.end(this, reason);
        }
        clearPointerState();
        stopVerticalScroll();
    }

    private void clearPointerState() {
        pressedButton = -1;
        dragged = false;
        dragDistance = 0.0;
        draggingScrollbar = false;
        scrollbarGrabOffset = 0.0;
        pressedHotspotId = null;
    }

    @Override
    public int zoomPercent() {
        return transform.scalePercent();
    }

    @Override
    public @Nullable Component placeholder() {
        return null;
    }

    @Override
    public void invalidateResources() {
        layoutDirty = true;
    }

    @Override
    public UiFocusState focusState() {
        return shell.focusState();
    }

    @Override
    public Component accessibleName() {
        return accessibleTitle;
    }

    @Override
    public boolean activate() {
        return false;
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (!canFocus()) {
            return false;
        }
        var editor = focusedEditor();
        if (editor != null) {
            editor.keyPressed(key, scan, modifiers);
            return true;
        }
        double stepY = Math.max(24.0, bounds().height() / 5.0);
        double stepX = Math.max(24.0, bounds().width() / 6.0);
        switch (key) {
            case GLFW.GLFW_KEY_UP -> scrollVertically(stepY);
            case GLFW.GLFW_KEY_DOWN -> scrollVertically(-stepY);
            case GLFW.GLFW_KEY_LEFT -> transform.panBy(stepX, 0);
            case GLFW.GLFW_KEY_RIGHT -> transform.panBy(-stepX, 0);
            case GLFW.GLFW_KEY_PAGE_UP -> scrollVertically(bounds().height() * 0.85);
            case GLFW.GLFW_KEY_PAGE_DOWN -> scrollVertically(-bounds().height() * 0.85);
            case GLFW.GLFW_KEY_HOME -> {
                transform.restore(transform.zoomIndex(), 0, 0);
                syncVerticalScroll();
            }
            case GLFW.GLFW_KEY_END -> {
                setVerticalPan(minPanY());
                syncVerticalScroll();
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean charTyped(char value, int modifiers) {
        var editor = focusedEditor();
        return canFocus() && editor != null && editor.charTyped(value, modifiers);
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        if (!canFocus() || !bounds().contains(x, y)) {
            return null;
        }
        VerticalScrollbar scrollbar = verticalScrollbar(bounds());
        if (scrollbar != null && scrollbar.track().contains(x, y)) {
            return UiPointerHit.leaf(this, x, y).preservingFocus();
        }
        double localX = transform.toLocalX(x);
        double localY = transform.toLocalY(y);
        Hotspot hit = findHotspot(localX, localY);
        BoardTarget target = hit == null ? null : targets.get(hit.id());
        UiPointerHit base;
        if (hit != null && hit.editor() != null) {
            UiPointerHit field = hit.editor().hitTest(localX, localY);
            base = field == null ? UiPointerHit.leaf(target, x, y).within(this) : field.within(target).within(this);
        } else if (hit != null && hit.actionable()) {
            base = UiPointerHit.leaf(target, x, y).within(this);
        } else {
            // 只读停靠点允许键盘定位，自动点击只认有动作的叶子。
            base = new UiPointerHit(List.of(this), x, y, target, null);
        }
        if (hit == null || hit.tooltip() == null || hit.tooltip().isEmpty()) {
            return base;
        }
        return JournalRichTooltip.attach(base, hit.tooltip(), UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
    }

    private Component label(Hotspot spot) {
        if (spot.tooltip() == null) return accessibleTitle;
        var lines = spot.tooltip().lines();
        return lines.isEmpty() ? accessibleTitle : lines.getFirst();
    }

    private UiRect screenBounds(Hotspot spot) {
        var rect = spot.rect();
        return new UiRect((int) Math.round(transform.toScreenX(rect.x())), (int) Math.round(transform.toScreenY(rect.y())),
                Math.max(1, (int) Math.round(rect.width() * transform.scale())),
                Math.max(1, (int) Math.round(rect.height() * transform.scale())));
    }

    @Override
    public List<UiLayoutNode> layoutNodes() {
        List<UiLayoutNode> nodes = new ArrayList<>(hotspots.size());
        UiRect clip = bounds();
        for (Hotspot spot : hotspots) {
            UiRect screenRect = screenBounds(spot);
            var kind = spot.actionable() ? UiLayoutNode.Kind.CONTROL : UiLayoutNode.Kind.ROW;
            if (spot.editor() != null) {
                kind = UiLayoutNode.Kind.TEXT_INPUT;
            }
            var node = new UiLayoutNode(kind, screenRect, label(spot), 0, UiLayoutNode.UNMEASURED,
                    isEnabled(), isVisible(), List.of());
            if (spot.actionable()) {
                node = node.identified("lightbox/" + spot.id(), targets.get(spot.id()));
            }
            nodes.add(node);
        }
        return List.of(new UiLayoutNode(UiLayoutNode.Kind.FRAME, clip, accessibleTitle, 0, UiLayoutNode.UNMEASURED,
                isEnabled(), isVisible(), nodes).identified(shell.layoutKey(), this).clippedTo(clip));
    }

    private @Nullable Hotspot findHotspot(double localX, double localY) {
        for (int i = hotspots.size() - 1; i >= 0; i--) {
            Hotspot spot = hotspots.get(i);
            if (spot.rect().contains(localX, localY)) {
                return spot;
            }
        }
        return null;
    }

    private @Nullable Hotspot findActionHotspot(double localX, double localY, int button) {
        for (int i = hotspots.size() - 1; i >= 0; i--) {
            Hotspot spot = hotspots.get(i);
            if (spot.action(button) != null && spot.rect().contains(localX, localY)) {
                return spot;
            }
        }
        return null;
    }

    private boolean scrollVertically(double screenDelta) {
        if (draggingScrollbar || !Double.isFinite(screenDelta)) return false;
        return verticalScroll.scrollByPixels(screenDelta);
    }

    @Override
    public void advanceFrame(long nowMillis) {
        int previousOffset = verticalScroll.offset();
        verticalScroll.advanceFrame(nowMillis);
        if (verticalScroll.offset() != previousOffset) {
            setVerticalPan(Math.max(scrollBottomPanY, scrollTopPanY - verticalScroll.offset() / transform.scale()));
        }
    }

    private void setVerticalPan(double panY) {
        transform.restore(transform.zoomIndex(), transform.panX(), panY);
    }

    private void stopVerticalScroll() {
        verticalScroll.setOffset(verticalScroll.offset());
    }

    private void syncVerticalScroll() {
        double panY = transform.panY();
        // 自由平移可越过正文；将当前位置纳入滚轮范围，避免接管时跳回边缘。
        scrollTopPanY = Math.max(0.0, panY);
        scrollBottomPanY = Math.min(minPanY(), panY);
        double scale = transform.scale();
        int travel = (int) Math.ceil((scrollTopPanY - scrollBottomPanY) * scale);
        verticalScroll.setContentHeight(bounds().height() + travel);
        verticalScroll.setOffset((int) Math.round((scrollTopPanY - panY) * scale));
    }

    private double minPanY() {
        return Math.min(0, bounds().height() / transform.scale() - boardHeight);
    }
}
