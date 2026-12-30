package com.meteorite.tools.probe.client;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.GuiMessageTag;
import net.minecraft.client.Minecraft;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.ChatVisiblity;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** 客户端主线程上的通知序列；保留实际入屏文字，不操作聊天记录或 Toast 队列。 */
public final class NotificationProbe {
    private static final int LIMIT = 64;
    private static final ArrayDeque<Notice> EVENTS = new ArrayDeque<>();
    private static int sequence;
    private static List<String> toastLines;
    private static String original;

    private NotificationProbe() {}

    /** 客户端进程内按序号增量读取，序号间断表示旧事件已被挤出。 */
    public static String notifications(int after) {
        return JournalSnapshot.json(EVENTS.stream().filter(event -> event.seq() > after).toList());
    }

    /** 聊天队列包含本地截图提示，网络收包事件看不到这类消息。 */
    public static void chat(GuiMessage message) {
        boolean system = GuiMessageTag.system().equals(message.tag()) || GuiMessageTag.systemSinglePlayer().equals(message.tag());
        boolean hidden = Minecraft.getInstance().options.chatVisibility().get() == ChatVisiblity.HIDDEN;
        record(system ? "system" : "chat", message.content().getString(), null, hidden);
    }

    /** Action Bar 独立于聊天队列，同一刻被覆盖的提示仍可回查。 */
    public static void overlay(String text) {
        record("overlay", text, null, false);
    }

    /** 同一个 Toast 可轮换内容，需在渲染时读取，不能只看加入队列的事件。 */
    public static void beginToast() {
        toastLines = new ArrayList<>();
        original = null;
    }

    /** 笔记通知另存裁切前的标题和条目。 */
    public static void journalText(String title, String description) {
        original = title + "\n" + description;
    }

    /** 捕获 Toast 内直接绘制的字符串。 */
    public static void drawText(String text) {
        if (toastLines != null && text != null) {
            toastLines.add(text);
        }
    }

    /** 按实际绘制顺序保留带样式文本中的码点。 */
    public static void drawText(FormattedCharSequence sequence) {
        if (toastLines == null) {
            return;
        }
        var line = new StringBuilder();
        sequence.accept((index, style, codePoint) -> {
            line.appendCodePoint(codePoint);
            return true;
        });
        toastLines.add(line.toString());
    }

    /** 每个展示实例独立去重，同文的两次弹出分别保留。 */
    public static String endToast(String previous) {
        String text = String.join("\n", toastLines);
        toastLines = null;
        if (!text.isEmpty() && !text.equals(previous)) {
            record("toast", text, original, false);
        }
        return text;
    }

    private static void record(String type, String text, String originalText, boolean hidden) {
        var client = Minecraft.getInstance();
        if (client.player == null) {
            return;
        }
        if (EVENTS.size() == LIMIT) {
            EVENTS.removeFirst();
        }
        EVENTS.addLast(new Notice(++sequence, client.player.tickCount, System.currentTimeMillis(),
                type, text, originalText, hidden || client.options.hideGui));
    }

    private record Notice(int seq, int tick, long timeMs, String type, String text, String originalText, boolean hidden) {}
}
