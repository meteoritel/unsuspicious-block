package com.meteorite.tools.probe.client.recipecards;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/** 在客户端游戏线程扫描 JEI 配方，并通过令牌和索引提交卡片导出。 */
public final class RecipeCardProbe {
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    private static final int SCAN_BUDGET = 128;
    private static final int PAGE_SIZE = 64;
    private static final List<ResourceLocation> SEALING_CARRIERS = List.of(
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "unsuspicious_sand"),
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "unsuspicious_gravel"));
    private static Selection selection;

    private RecipeCardProbe() {}

    /**
     * 用 JSON 筛选参数开启清单扫描并返回摘要。需要 JEI 已就绪，且没有正在处理的导出请求。
     */
    public static String begin(String token, String filtersJson) {
        if (RecipeCardExports.isBusy()) {
            throw new IllegalStateException("已有配方卡片正在导出");
        }
        Filters filters = Objects.requireNonNull(GSON.fromJson(filtersJson, Filters.class), "缺少配方筛选条件");
        IJeiRuntime runtime = RecipeCardJeiPlugin.requireRuntime();
        invalidateSelection();
        List<IRecipeCategory<?>> available;
        try (var categories = runtime.getRecipeManager().createRecipeCategoryLookup().get()) {
            available = categories.toList();
        }
        selection = new Selection(token, runtime, filters, available);
        return selection.summary();
    }

    /** 推进当前令牌的分段扫描，返回状态、累计条目数和扫描错误。 */
    public static String step(String token) {
        Selection current = requireSelection(token);
        if (current.state == State.SCANNING) {
            try {
                current.scanBatch();
            } catch (RuntimeException | LinkageError exception) {
                current.fail(exception);
            }
        }
        return current.summary();
    }

    /** 读取就绪清单中从偏移开始的一页。失效令牌和尚未就绪的清单会报错。 */
    public static String page(String token, int offset) {
        Selection current = requireReadySelection(token);
        if (offset < 0 || offset > current.entries.size()) {
            throw new IllegalArgumentException("无效的配方清单偏移：" + offset);
        }
        JsonArray page = new JsonArray();
        int size = Math.min(PAGE_SIZE, current.entries.size() - offset);
        for (int index = offset; index < offset + size; index++) {
            page.add(current.entries.get(index).describe(index, current.occurrences[index]));
        }
        return GSON.toJson(page);
    }

    /** 按当前清单索引提交一次导出，返回由调用端提供的请求 ID。 */
    public static String submit(String token, int index, String optionsJson) {
        Selection current = requireReadySelection(token);
        if (index < 0 || index >= current.entries.size()) {
            throw new IllegalArgumentException("无效的配方索引：" + index);
        }
        var options = Objects.requireNonNull(GSON.fromJson(optionsJson, RecipeCardExports.Options.class),
                "缺少配方导出参数");
        return current.entries.get(index).submit(options);
    }

    /** 按原请求 ID 只读查询最近一次导出，写盘完成后状态为 done。 */
    public static String status(String id) {
        return RecipeCardExports.status(id);
    }

    static void invalidateSelection() {
        Selection previous = selection;
        selection = null;
        if (previous != null) {
            previous.closeScan();
        }
    }

    private static Selection requireSelection(String token) {
        if (selection == null || !selection.token.equals(token)) {
            throw new IllegalStateException("配方清单会话已失效，请重新获取");
        }
        return selection;
    }

    private static Selection requireReadySelection(String token) {
        Selection current = requireSelection(token);
        if (current.state != State.READY) {
            throw new IllegalStateException("配方清单尚未就绪");
        }
        return current;
    }

    private enum State {
        SCANNING, READY, FAILED
    }

    private record Summary(String token, String state, int total, String error) {}

    private record Filters(Set<String> namespaces, Set<String> categories, Set<String> recipes,
                           boolean sealingPreviews) {
        Filters {
            namespaces = Set.copyOf(namespaces);
            categories = Set.copyOf(categories);
            recipes = Set.copyOf(recipes);
        }

        boolean acceptsCategory(ResourceLocation categoryId) {
            return categories.isEmpty() || categories.contains(categoryId.toString());
        }

        boolean matches(ResourceLocation categoryId, ResourceLocation recipeId) {
            String namespace = (recipeId == null ? categoryId : recipeId).getNamespace();
            return (namespaces.contains("*") || namespaces.contains(namespace))
                    && (recipes.isEmpty() || recipeId != null && recipes.contains(recipeId.toString()));
        }
    }

    private static final class Selection {
        private final String token;
        private final IJeiRuntime runtime;
        private final Filters filters;
        private final List<IRecipeCategory<?>> categories;
        private final List<Entry<?>> entries = new ArrayList<>();
        private int[] occurrences;
        private int categoryIndex;
        private CategoryScan<?> scan;
        private State state = State.SCANNING;
        private String error;

        Selection(String token, IJeiRuntime runtime, Filters filters, List<IRecipeCategory<?>> categories) {
            this.token = token;
            this.runtime = runtime;
            this.filters = filters;
            this.categories = categories;
        }

        String summary() {
            return GSON.toJson(new Summary(token, state.name().toLowerCase(Locale.ROOT), entries.size(), error));
        }

        void scanBatch() {
            int budget = SCAN_BUDGET;
            while (budget > 0 && categoryIndex < categories.size()) {
                if (scan == null) {
                    IRecipeCategory<?> category = categories.get(categoryIndex);
                    if (!filters.acceptsCategory(category.getRecipeType().getUid())) {
                        categoryIndex++;
                        continue;
                    }
                    scan = new CategoryScan<>(runtime, category);
                }
                if (scan.recipes.hasNext()) {
                    scan.collect(filters, entries);
                    budget--;
                } else {
                    closeScan();
                    categoryIndex++;
                }
            }
            if (categoryIndex == categories.size()) {
                finish();
            }
        }

        private void finish() {
            if (filters.sealingPreviews()) {
                addSealingPreviews();
            }
            entries.sort(Comparator.comparing(Entry<?>::orderingKey)
                    .thenComparingInt(entry -> entry.sourceIndex() == null ? 0 : entry.sourceIndex()));
            occurrences = new int[entries.size()];
            Map<String, Integer> counts = new HashMap<>();
            for (int index = 0; index < entries.size(); index++) {
                Entry<?> entry = entries.get(index);
                if (entry.id() != null) {
                    occurrences[index] = counts.merge(entry.orderingKey(), 1, Integer::sum) - 1;
                }
            }
            state = State.READY;
        }

        private void addSealingPreviews() {
            var craftingType = RecipeTypes.CRAFTING;
            ResourceLocation categoryId = craftingType.getUid();
            if (!filters.acceptsCategory(categoryId)) {
                return;
            }
            for (ResourceLocation carrier : SEALING_CARRIERS) {
                ResourceLocation id = carrier.withSuffix("_sealing");
                if (!filters.matches(categoryId, id) || entries.stream().anyMatch(entry -> id.equals(entry.id()))) {
                    continue;
                }
                if (categories.stream().noneMatch(category -> craftingType.equals(category.getRecipeType()))) {
                    throw new IllegalStateException("JEI 清单缺少工作台分类：" + categoryId);
                }
                var category = runtime.getRecipeManager().getRecipeCategory(craftingType);
                entries.add(new Entry<>(category, SealingPreview.create(id, carrier), id, null, true));
            }
        }

        void closeScan() {
            if (scan != null) {
                CategoryScan<?> previous = scan;
                scan = null;
                previous.stream.close();
            }
        }

        void fail(Throwable failure) {
            try {
                closeScan();
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            state = State.FAILED;
            error = failure.toString();
        }
    }

    private static final class CategoryScan<R> {
        private final IRecipeCategory<R> category;
        private final Stream<R> stream;
        private final Iterator<R> recipes;
        private int sourceIndex;

        CategoryScan(IJeiRuntime runtime, IRecipeCategory<R> category) {
            this.category = category;
            stream = runtime.getRecipeManager().createRecipeLookup(category.getRecipeType()).get();
            try {
                recipes = stream.iterator();
            } catch (RuntimeException | LinkageError exception) {
                stream.close();
                throw exception;
            }
        }

        void collect(Filters filters, List<Entry<?>> entries) {
            R recipe = recipes.next();
            int index = sourceIndex++;
            ResourceLocation id = category.getRegistryName(recipe);
            if (filters.matches(category.getRecipeType().getUid(), id)) {
                entries.add(new Entry<>(category, recipe, id, index, false));
            }
        }
    }

    private record Entry<R>(IRecipeCategory<R> category, R recipe, ResourceLocation id,
                            Integer sourceIndex, boolean sealingPreview) {
        String orderingKey() {
            return category.getRecipeType().getUid() + "/" + (id == null ? "" : id.toString());
        }

        JsonObject describe(int index, int occurrence) {
            JsonObject descriptor = new JsonObject();
            descriptor.addProperty("index", index);
            descriptor.addProperty("category", category.getRecipeType().getUid().toString());
            descriptor.addProperty("recipe", id == null ? null : id.toString());
            descriptor.addProperty("sourceIndex", sourceIndex);
            descriptor.addProperty("occurrence", id == null ? null : Integer.valueOf(occurrence));
            descriptor.addProperty("anonymous", id == null);
            descriptor.addProperty("title", category.getTitle().getString());
            if (sealingPreview) {
                descriptor.addProperty("preview", "assembled_sealing_example");
                descriptor.addProperty("payload", SealingPreview.PAYLOAD_ID.toString());
            }
            return descriptor;
        }

        String submit(RecipeCardExports.Options options) {
            return RecipeCardExports.submit(category, recipe, options);
        }
    }
}
