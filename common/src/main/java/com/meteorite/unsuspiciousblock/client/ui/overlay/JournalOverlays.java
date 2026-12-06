package com.meteorite.unsuspiciousblock.client.ui.overlay;

import com.meteorite.meteosuikit.api.control.UiLightbox;
import com.meteorite.meteosuikit.api.control.UiOverlay;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiInputScope;
import com.meteorite.meteosuikit.api.input.UiInteractionSession;
import com.meteorite.meteosuikit.api.render.UiLayer;
import net.minecraft.client.gui.Font;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 管理笔记覆盖面的层序、输入退出与关闭清理。 */
public final class JournalOverlays {
    private static final int ROOT_MASK = 0x88000000;
    private static final int CHILD_MASK = 0x22000000;

    /** 场景覆盖面的准备与关闭业务。 */
    public interface Surface {
        /** 返回与覆盖面同生命周期的呈现层。 */
        UiLayer layer();

        /** 使用最新视口与字体准备呈现。 */
        void prepare(Font font);

        /** 资源更新时使相关布局或呈现缓存失效。 */
        default void invalidateResources() { }

        /** 自栈中移除后结束本层编辑。 */
        default void closed() { }

        /** Esc 是否直接退出本层，包括控件仍持有局部编辑时。 */
        default boolean dismissOnEscape() { return false; }
    }

    private record ActiveSurface(UiLayer layer, Consumer<Font> prepare, Runnable invalidateResources,
                                 Runnable closed, boolean dismissOnEscape, @Nullable BooleanSupplier handleEscape) {
    }

    private int width = 1;
    private int height = 1;
    private final List<ActiveSurface> stack = new ArrayList<>();
    private List<UiLayer> layers = List.of();

    /** 返回当前逻辑视口宽度。 */
    public int width() {
        return width;
    }

    /** 返回当前逻辑视口高度。 */
    public int height() {
        return height;
    }

    /** 设置各覆盖面共用的逻辑视口尺寸。 */
    public void setBounds(int width, int height) {
        this.width = width;
        this.height = height;
    }

    /** 是否存在覆盖面。 */
    public boolean isOpen() {
        return !stack.isEmpty();
    }

    /** 返回从底到顶的呈现层，供宿主登记渲染与输入作用域。 */
    public List<UiLayer> layers() {
        return layers;
    }

    /** 结清旧栈后打开新的根浮层。 */
    public void open(Surface surface) {
        closeAll();
        push(surface);
    }

    /** 结清旧栈后打开根灯箱，每次准备时使用最新视口尺寸。 */
    public void open(UiLightbox lightbox) {
        open(lightbox, null);
    }

    /** 打开根灯箱，允许内容在外壳处理 Esc 前消费视图内的返回动作。 */
    public void open(UiLightbox lightbox, @Nullable BooleanSupplier handleEscape) {
        closeAll();
        push(new ActiveSurface(lightbox.layer(), font -> lightbox.prepare(font, width, height),
                lightbox::invalidateResources, lightbox::onClosed, false, handleEscape));
    }

    /** 压入子浮层，保留下层的内容与焦点，Esc 退回下层。 */
    public void push(Surface surface) {
        push(new ActiveSurface(surface.layer(), surface::prepare, surface::invalidateResources, surface::closed,
                surface.dismissOnEscape(), null));
    }

    private void push(ActiveSurface next) {
        stack.add(next);
        layers = stack.stream().map(ActiveSurface::layer).toList();
        next.layer().scope().setEscape(this::pop);
    }

    /** 在外壳收到 Esc 前交由活动覆盖面处理局部返回或直接关闭。 */
    public boolean dismissOnEscape(UiInputScope active) {
        if (stack.isEmpty()) return false;
        ActiveSurface top = stack.getLast();
        if (top.layer().scope() != active) return false;
        if (top.dismissOnEscape()) {
            pop();
            return true;
        }
        return top.handleEscape() != null && active.interaction().pointerTarget() == null
                && top.handleEscape().getAsBoolean();
    }

    /** 创建使用统一暗幕的浮层呈现，叠层时减轻遮光以保留下层内容的可读性。 */
    public UiLayer layer(UiOverlay overlay, UiLayer.Painter painter) {
        return new UiLayer(overlay.inputScope(), (graphics, font, pointer, depth) -> {
            int mask = depth == 0 ? ROOT_MASK : CHILD_MASK;
            overlay.render(graphics, new UiRect(0, 0, width, height), depth, mask,
                    () -> painter.render(graphics, font, pointer, depth));
        }, overlay);
    }

    /** 从底到顶准备所有仍在呈现的覆盖面。 */
    public void prepare(Font font) {
        for (ActiveSurface surface : stack) {
            surface.prepare().accept(font);
        }
    }

    /** 通知所有仍在呈现的覆盖面刷新资源。 */
    public void invalidateResources() {
        for (ActiveSurface surface : stack) {
            surface.invalidateResources().run();
        }
    }

    /** 关闭整个覆盖层栈。 */
    public void close() {
        closeAll();
    }

    /** 从顶到底结束各层交互，再调用对应的关闭清理。 */
    public void closeAll() {
        while (isOpen()) {
            pop();
        }
    }

    /** 移除栈顶覆盖面，下层交还给宿主路由器继续交互。 */
    public void pop() {
        if (stack.isEmpty()) return;
        ActiveSurface previous = stack.removeLast();
        layers = stack.stream().map(ActiveSurface::layer).toList();
        previous.layer().scope().interaction().end(UiInteractionSession.EndReason.CANCEL);
        previous.closed().run();
    }
}
