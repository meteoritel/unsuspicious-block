package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.Constants;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.TransformingClassLoader;
import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.IModuleLayerManager.Layer;
import cpw.mods.modlauncher.api.ITransformerActivity.Type;
import cpw.mods.modlauncher.api.ITransformerAuditTrail;
import org.jetbrains.annotations.NotNull;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 定位 ModLauncher 实际定义的类，并用转换记录核验模块字节是否可用。 */
final class LootModifierCode {
    private static final int MAX_CLASS_BYTES = 256 * 1024;
    private static final Set<Failure> REPORTED_GLOBAL = ConcurrentHashMap.newKeySet();
    private static final boolean EXTERNAL_TRANSFORMER = ManagementFactory.getRuntimeMXBean().getInputArguments()
            .stream().anyMatch(argument -> argument.startsWith("-javaagent:")
                    || argument.startsWith("-agentpath:") || argument.startsWith("-agentlib:"));

    private static final ClassValue<Read> CLASSES = new ClassValue<>() {
        @Override
        protected Read computeValue(@NotNull Class<?> type) {
            try {
                return new Read(read(type), null);
            } catch (Unavailable failure) {
                return new Read(null, failure.reason());
            }
        }
    };

    private LootModifierCode() {}

    static ClassNode require(Class<?> type) {
        if (EXTERNAL_TRANSFORMER) {
            reportGlobal(Failure.EXTERNAL_AGENT, "Detected external JVM agents; using fallback analysis for third-party GLM bytecode");
            throw new Unavailable(Failure.EXTERNAL_AGENT);
        }
        ClassLoader loader = type.getClassLoader();
        if (type.isHidden() || !(loader instanceof TransformingClassLoader transforming)
                || loader.getClass() != TransformingClassLoader.class
                || loader != LootModifierCode.class.getClassLoader()) {
            throw new Unavailable(Failure.DEFINING_LOADER);
        }
        try {
            var launcher = Launcher.INSTANCE;
            var layer = launcher.findLayerManager().flatMap(manager -> manager.getLayer(Layer.GAME));
            if (layer.isEmpty() || layer.get() != type.getModule().getLayer()
                    || transforming.getLoadedClass(type.getName()) != type) {
                throw new Unavailable(Failure.DEFINING_LOADER);
            }
            ITransformerAuditTrail audit = launcher.environment().getProperty(IEnvironment.Keys.AUDITTRAIL.get())
                    .orElseThrow(() -> {
                        reportGlobal(Failure.AUDIT_UNAVAILABLE, "ModLauncher transformation audit is unavailable; using fallback analysis for third-party GLM bytecode");
                        return new Unavailable(Failure.AUDIT_UNAVAILABLE);
                    });
            if (List.copyOf(audit.getActivityFor(type.getName())).stream()
                    .anyMatch(activity -> activity.getType() != Type.REASON)) {
                throw new Unavailable(Failure.TRANSFORMED);
            }
            Read read = CLASSES.get(type);
            if (read.failure() != null) throw new Unavailable(read.failure());
            return read.node();
        } catch (LinkageError | SecurityException exception) {
            reportGlobal(Failure.AUDIT_UNAVAILABLE, "Could not access the ModLauncher transformation audit; using fallback analysis for third-party GLM bytecode");
            throw new Unavailable(Failure.AUDIT_UNAVAILABLE);
        }
    }

    private static void reportGlobal(Failure failure, String message) {
        if (REPORTED_GLOBAL.add(failure)) {
            Constants.LOG.info("{} {}", Constants.LOG_TAG, message);
        }
    }

    enum Failure { EXTERNAL_AGENT, DEFINING_LOADER, AUDIT_UNAVAILABLE, TRANSFORMED, MODULE_SOURCE, SIZE_LIMIT }

    record Read(ClassNode node, Failure failure) {}

    static final class Unavailable extends RuntimeException {
        private final Failure reason;

        private Unavailable(Failure reason) {
            super(reason.name(), null, false, false);
            this.reason = reason;
        }

        Failure reason() {
            return reason;
        }
    }

    private static ClassNode read(Class<?> type) {
        var module = type.getModule();
        var source = type.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) throw new Unavailable(Failure.MODULE_SOURCE);
        var resolved = module.getLayer().configuration().findModule(module.getName());
        if (resolved.isEmpty()) throw new Unavailable(Failure.MODULE_SOURCE);
        var reference = resolved.get().reference();
        String name = type.getName().replace('.', '/');
        try {
            if (!reference.location().equals(Optional.of(source.getLocation().toURI()))) throw new Unavailable(Failure.MODULE_SOURCE);
            try (var reader = reference.open()) {
                var resource = reader.open(name + ".class");
                if (resource.isEmpty()) throw new Unavailable(Failure.MODULE_SOURCE);
                try (var stream = resource.get()) {
                    byte[] bytes = stream.readNBytes(MAX_CLASS_BYTES + 1);
                    if (bytes.length > MAX_CLASS_BYTES) throw new Unavailable(Failure.SIZE_LIMIT);
                    var classReader = new ClassReader(bytes);
                    if (!classReader.getClassName().equals(name)) throw new Unavailable(Failure.MODULE_SOURCE);
                    var node = new ClassNode();
                    classReader.accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                    return node;
                }
            }
        } catch (IOException | URISyntaxException | IllegalArgumentException exception) {
            throw new Unavailable(Failure.MODULE_SOURCE);
        }
    }
}
