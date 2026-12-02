package com.meteorite.unsuspiciousblock.platform;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.platform.services.IPanningConfig;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Fabric 淘盘配置实现——全局 JSON，位于 config/unsuspiciousblock/panning.json。
 * <p>
 * 文件缺失或字段缺失时写入默认值；越界值按接口常量夹取，保证运行期取到的始终是合法数值。
 */
public class FabricPanningConfig implements IPanningConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String CONFIG_DIR_NAME = "unsuspiciousblock";
    private static final String CONFIG_FILE_NAME = "panning.json";

    private final ConfigData data;

    public FabricPanningConfig() {
        this.data = loadConfig();
    }

    @Override
    public int getSpawnIntervalTicks() {
        return clamp(this.data.spawn_interval_ticks, DEFAULT_SPAWN_INTERVAL_TICKS,
                MIN_SPAWN_INTERVAL_TICKS, MAX_SPAWN_INTERVAL_TICKS);
    }

    @Override
    public int getMaxNaturalPerDimension() {
        return clamp(this.data.max_natural_per_dimension, DEFAULT_MAX_PER_DIMENSION,
                MIN_MAX_PER_DIMENSION, MAX_MAX_PER_DIMENSION);
    }

    @Override
    public int getMinLifetimeTicks() {
        return clamp(this.data.min_lifetime_ticks, DEFAULT_MIN_LIFETIME_TICKS,
                MIN_LIFETIME_TICKS, MAX_LIFETIME_TICKS);
    }

    @Override
    public int getMaxLifetimeTicks() {
        int min = getMinLifetimeTicks();
        return Math.max(min, clamp(this.data.max_lifetime_ticks, DEFAULT_MAX_LIFETIME_TICKS,
                MIN_LIFETIME_TICKS, MAX_LIFETIME_TICKS));
    }

    @Override
    public int getPanDurationTicks() {
        return clamp(this.data.pan_duration_ticks, DEFAULT_PAN_DURATION_TICKS,
                MIN_PAN_DURATION_TICKS, MAX_PAN_DURATION_TICKS);
    }

    @Override
    public int getSpacingBlocks() {
        return clamp(this.data.spacing_blocks, DEFAULT_SPACING_BLOCKS,
                MIN_SPACING_BLOCKS, MAX_SPACING_BLOCKS);
    }

    @Override
    public int getPanUses() {
        return clamp(this.data.pan_uses, DEFAULT_PAN_USES, MIN_PAN_USES, MAX_PAN_USES);
    }

    @Override
    public int getHarvestCooldownTicks() {
        return clamp(this.data.harvest_cooldown_ticks, DEFAULT_HARVEST_COOLDOWN_TICKS,
                0, MAX_HARVEST_COOLDOWN_TICKS);
    }

    @Override
    public double getGoldPanLuckBonus() {
        return clamp(this.data.gold_pan_luck_bonus, DEFAULT_GOLD_PAN_LUCK_BONUS,
                MIN_PAN_LUCK_MODIFIER, MAX_PAN_LUCK_MODIFIER);
    }

    @Override
    public double getObsidianPanLuckPenalty() {
        return clamp(this.data.obsidian_pan_luck_penalty, DEFAULT_OBSIDIAN_PAN_LUCK_PENALTY,
                MIN_PAN_LUCK_MODIFIER, MAX_PAN_LUCK_MODIFIER);
    }

    @Override
    public double getGoldPanRegenerationChance() {
        return clamp(this.data.gold_pan_regeneration_chance, DEFAULT_GOLD_PAN_REGENERATION_CHANCE,
                MIN_REGENERATION_CHANCE, MAX_REGENERATION_CHANCE);
    }

    private static int clamp(Integer value, int fallback, int min, int max) {
        int raw = value != null ? value : fallback;
        return Math.clamp(raw, min, max);
    }

    private static double clamp(Double value, double fallback, double min, double max) {
        double raw = value != null ? value : fallback;
        return Math.clamp(raw, min, max);
    }

    // 读取配置；文件不存在或不可解析时写入一份默认配置
    private static ConfigData loadConfig() {
        Path path = configPath();
        if (Files.exists(path)) {
            try (Reader reader = Files.newBufferedReader(path, java.nio.charset.StandardCharsets.UTF_8)) {
                ConfigData loaded = GSON.fromJson(reader, ConfigData.class);
                if (loaded != null) {
                    return loaded;
                }
            } catch (Exception exception) {
                Constants.LOG.error(Constants.LOG_TAG + "Failed to parse Fabric panning config {}; using defaults", path, exception);
            }
        }
        ConfigData defaults = new ConfigData();
        save(path, defaults);
        return defaults;
    }

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir()
                .resolve(CONFIG_DIR_NAME)
                .resolve(CONFIG_FILE_NAME);
    }

    private static void save(Path path, ConfigData data) {
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path, java.nio.charset.StandardCharsets.UTF_8)) {
                GSON.toJson(data, writer);
            }
        } catch (IOException exception) {
            Constants.LOG.error(Constants.LOG_TAG + "Failed to write Fabric panning config {}", path, exception);
        }
    }

    /**
     * 配置文件数据结构——字段名即 JSON 键名，缺失时回落到默认值。
     * <p>
     * 字段由 Gson 通过反射写入，因此不能声明为 final；JSON 中缺失的键会保留字段初始化值。
     */
    @SuppressWarnings("FieldMayBeFinal")
    private static final class ConfigData {
        private Integer spawn_interval_ticks = DEFAULT_SPAWN_INTERVAL_TICKS;
        private Integer max_natural_per_dimension = DEFAULT_MAX_PER_DIMENSION;
        private Integer min_lifetime_ticks = DEFAULT_MIN_LIFETIME_TICKS;
        private Integer max_lifetime_ticks = DEFAULT_MAX_LIFETIME_TICKS;
        private Integer pan_duration_ticks = DEFAULT_PAN_DURATION_TICKS;
        private Integer spacing_blocks = DEFAULT_SPACING_BLOCKS;
        private Integer pan_uses = DEFAULT_PAN_USES;
        private Integer harvest_cooldown_ticks = DEFAULT_HARVEST_COOLDOWN_TICKS;
        private Double gold_pan_luck_bonus = DEFAULT_GOLD_PAN_LUCK_BONUS;
        private Double obsidian_pan_luck_penalty = DEFAULT_OBSIDIAN_PAN_LUCK_PENALTY;
        private Double gold_pan_regeneration_chance = DEFAULT_GOLD_PAN_REGENERATION_CHANCE;
    }
}
