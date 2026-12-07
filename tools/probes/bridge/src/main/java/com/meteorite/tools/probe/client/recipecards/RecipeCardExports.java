package com.meteorite.tools.probe.client.recipecards;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.meteorite.tools.probe.ProbeBridge;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import mezz.jei.api.recipe.category.IRecipeCategory;
import net.minecraft.Util;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

/** 在客户端帧末处理单个导出请求，由 IO 线程发布写盘结果。 */
final class RecipeCardExports {
    private static final Gson GSON = new Gson();
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String LOG_TAG = "[" + ProbeBridge.ID + "] ";
    private static final int MAX_SCALE = 6;
    private static volatile Job current;

    private RecipeCardExports() {}

    /** 是否还有排队、渲染或写入中的请求。 */
    static boolean isBusy() {
        Job job = current;
        return job != null && !job.status.state().finished();
    }

    /**
     * 调用方提供唯一 id，传输超时后可查询原请求而无需再次提交。
     */
    static <R> String submit(IRecipeCategory<R> category, R recipe, Options options) {
        if (isBusy()) {
            throw new IllegalStateException("已有配方卡片正在导出");
        }
        Path destination = options.validateDestination();
        current = new Job(options, destination, () -> CardRenderer.render(category, recipe, options));
        return options.id();
    }

    /** 返回单个请求的 JSON 状态；写入成功后才报告 done。 */
    static String status(String id) {
        Job job = current;
        if (job == null || !job.options.id().equals(id)) {
            JsonObject unknown = new JsonObject();
            unknown.addProperty("state", "unknown");
            unknown.addProperty("id", id);
            return GSON.toJson(unknown);
        }
        return job.status.json();
    }

    static void runtimeUnavailable() {
        Job job = current;
        if (job != null && job.status.state() == State.QUEUED) {
            job.renderer = null;
            job.fail(new IllegalStateException("JEI 已重新加载，请重新获取配方清单"));
        }
    }

    static void afterFrame(RenderFrameEvent.Post event) {
        Job job = current;
        if (job == null || job.status.state() != State.QUEUED) {
            return;
        }
        Supplier<CardRenderer.Card> renderer = job.renderer;
        job.renderer = null;
        try {
            job.update(State.RENDERING, new JsonObject());
            CardRenderer.Card card = renderer.get();
            try {
                job.update(State.WRITING, card.metadata());
                Util.ioPool().execute(() -> write(job, card));
            } catch (RuntimeException exception) {
                card.image().close();
                throw exception;
            }
        } catch (Exception | LinkageError exception) {
            job.fail(exception);
        }
    }

    private static void write(Job job, CardRenderer.Card card) {
        Path temporary = null;
        try (NativeImage image = card.image()) {
            Path destination = job.destination;
            Files.createDirectories(destination.getParent());
            temporary = Files.createTempFile(destination.getParent(), ".recipe-card-", ".png");
            image.writeToFile(temporary);
            if (job.options.overwrite()) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(temporary, destination);
            }
        } catch (Exception exception) {
            job.fail(exception);
            return;
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException exception) {
                    LOGGER.warn(LOG_TAG + "清理临时 PNG 失败：{}", temporary, exception);
                }
            }
        }
        job.update(State.DONE, card.metadata());
    }

    record Options(String id, String path, int scale, int variant, boolean overwrite) {
        Path validateDestination() {
            Objects.requireNonNull(id, "导出请求缺少 id");
            Objects.requireNonNull(path, "导出请求缺少 path");
            Path destination = Path.of(path);
            if (id.isBlank() || !destination.isAbsolute() || !path.endsWith(".png")) {
                throw new IllegalArgumentException("导出需要唯一 id 与绝对 PNG 路径");
            }
            if (scale < 1 || scale > MAX_SCALE || variant < 0) {
                throw new IllegalArgumentException("scale 需在 1–6 之间，variant 需为非负整数");
            }
            if (!overwrite && Files.exists(destination)) {
                throw new IllegalArgumentException("输出已存在：" + destination);
            }
            return destination;
        }
    }

    private enum State {
        QUEUED, RENDERING, WRITING, DONE, FAILED;

        boolean finished() {
            return this == DONE || this == FAILED;
        }
    }

    private record Status(State state, String json) {}

    private static final class Job {
        final Options options;
        final Path destination;
        Supplier<CardRenderer.Card> renderer;
        volatile Status status;

        Job(Options options, Path destination, Supplier<CardRenderer.Card> renderer) {
            this.options = options;
            this.destination = destination;
            this.renderer = renderer;
            update(State.QUEUED, new JsonObject());
        }

        void update(State state, JsonObject metadata) {
            JsonObject result = metadata.deepCopy();
            result.addProperty("id", options.id());
            result.addProperty("state", state.name().toLowerCase(Locale.ROOT));
            result.addProperty("path", options.path());
            status = new Status(state, GSON.toJson(result));
        }

        void fail(Throwable exception) {
            LOGGER.error(LOG_TAG + "导出失败：{}", options.path(), exception);
            JsonObject result = new JsonObject();
            result.addProperty("error", exception.toString());
            update(State.FAILED, result);
        }
    }
}
