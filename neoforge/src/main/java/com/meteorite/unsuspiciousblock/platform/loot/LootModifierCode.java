package com.meteorite.unsuspiciousblock.platform.loot;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.TransformingClassLoader;
import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.IModuleLayerManager.Layer;
import cpw.mods.modlauncher.api.ITransformerActivity.Type;
import cpw.mods.modlauncher.api.ITransformerAuditTrail;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.URISyntaxException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/** 定位 ModLauncher 实际定义的类，并用转换记录核验模块字节是否可用。 */
final class LootModifierCode {
    private static final int MAX_CLASS_BYTES = 256 * 1024;
    private static final String MOD_LAUNCHER_VERSION = "11.0.5";
    // SecureJarHandler 3.0.8 的模块描述符没有版本。用实际定义链的类文件核验该契约。
    private static final String MODULE_LOADER_SHA256 = "1ea195fe3b32c95e7232f49c14750b9245a664e3b66c89e298c31371d8b36376";
    private static final boolean SUPPORTED_LAUNCHER = supportsLauncher();
    private static final boolean EXTERNAL_TRANSFORMER = ManagementFactory.getRuntimeMXBean().getInputArguments()
            .stream().anyMatch(argument -> argument.startsWith("-javaagent:")
                    || argument.startsWith("-agentpath:") || argument.startsWith("-agentlib:"));

    private static final ClassValue<Optional<ClassNode>> CLASSES = new ClassValue<>() {
        @Override
        protected Optional<ClassNode> computeValue(@NotNull Class<?> type) {
            return Optional.ofNullable(read(type));
        }
    };

    private LootModifierCode() {}

    static @Nullable ClassNode find(Class<?> type) {
        ITransformerAuditTrail audit = auditFor(type);
        if (audit == null) return null;
        var activities = List.copyOf(audit.getActivityFor(type.getName()));
        if (activities.stream().anyMatch(activity -> activity.getType() != Type.REASON)) return null;
        return CLASSES.get(type).orElse(null);
    }

    private static @Nullable ITransformerAuditTrail auditFor(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        if (!SUPPORTED_LAUNCHER || EXTERNAL_TRANSFORMER || type.isHidden() || loader == null
                || loader.getClass() != TransformingClassLoader.class || loader != LootModifierCode.class.getClassLoader()) {
            return null;
        }
        var launcher = Launcher.INSTANCE;
        var liveLayer = launcher.findLayerManager().flatMap(manager -> manager.getLayer(Layer.GAME));
        if (liveLayer.isEmpty() || liveLayer.get() != type.getModule().getLayer()
                || ((TransformingClassLoader) loader).getLoadedClass(type.getName()) != type) return null;
        return launcher.environment().getProperty(IEnvironment.Keys.AUDITTRAIL.get()).orElse(null);
    }

    private static boolean supportsLauncher() {
        var launcher = TransformingClassLoader.class.getModule().getDescriptor();
        if (launcher == null || !launcher.rawVersion().orElse("").equals(MOD_LAUNCHER_VERSION)) return false;
        Class<?> loader = TransformingClassLoader.class.getSuperclass();
        try (var bytes = loader.getModule().getResourceAsStream(loader.getName().replace('.', '/') + ".class")) {
            if (bytes == null) return false;
            var digest = MessageDigest.getInstance("SHA-256").digest(bytes.readAllBytes());
            return HexFormat.of().formatHex(digest).equals(MODULE_LOADER_SHA256);
        } catch (IOException | NoSuchAlgorithmException exception) {
            return false;
        }
    }

    private static @Nullable ClassNode read(Class<?> type) {
        var module = type.getModule();
        var source = type.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) return null;
        var resolved = module.getLayer().configuration().findModule(module.getName());
        if (resolved.isEmpty()) return null;
        var reference = resolved.get().reference();
        String name = type.getName().replace('.', '/');
        try {
            if (!reference.location().equals(Optional.of(source.getLocation().toURI()))) return null;
            try (var reader = reference.open()) {
                var resource = reader.open(name + ".class");
                if (resource.isEmpty()) return null;
                try (var stream = resource.get()) {
                    byte[] bytes = stream.readNBytes(MAX_CLASS_BYTES + 1);
                    if (bytes.length > MAX_CLASS_BYTES) return null;
                    var classReader = new ClassReader(bytes);
                    if (!classReader.getClassName().equals(name)) return null;
                    var node = new ClassNode();
                    classReader.accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                    return node;
                }
            }
        } catch (IOException | URISyntaxException | IllegalArgumentException exception) {
            return null;
        }
    }
}
