import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import me.lucko.spark.proto.SparkSamplerProtos.SamplerData;
import me.lucko.spark.proto.SparkSamplerProtos.StackTraceNode;

/** 从本地性能基准样本提取线程热点。 */
class SparkProfileSummary {
    private static final int PATH_DEPTH = 8;
    private static final int LIMIT = 20;

    public static void main(String[] args) throws Exception {
        var source = Path.of(args[0]);
        String threadName = args.length > 1 ? args[1] : "Server thread";
        List<String> filters = args.length > 2 ? List.of(args).subList(2, args.length) : List.of();
        var profile = SamplerData.parseFrom(Files.readAllBytes(source));
        System.out.println(source.getFileName() + " start=" + Instant.ofEpochMilli(profile.getMetadata().getStartTime()));
        profile.getTimeWindowStatisticsMap().forEach((window, stats) ->
                System.out.printf("window=%d start=%s end=%s ticks=%d TPS=%.2f median=%.2f max=%.2f processCpu=%.2f systemCpu=%.2f%n",
                        window, Instant.ofEpochMilli(stats.getStartTime()), Instant.ofEpochMilli(stats.getEndTime()),
                        stats.getTicks(), stats.getTps(), stats.getMsptMedian(), stats.getMsptMax(),
                        stats.getCpuProcess(), stats.getCpuSystem()));
        for (var thread : profile.getThreadsList()) {
            if (!thread.getName().equals(threadName)) continue;
            var nodes = thread.getChildrenList();
            var refs = thread.getChildrenRefsList();
            System.out.printf("%s samples=%s stackFrames=%d rootRefs=%s%n",
                    thread.getName(), thread.getTimesList(), nodes.size(), refs);
            Map<String, Double> self = new HashMap<>();
            Map<String, Double> paths = new HashMap<>();
            for (int ref : refs) walk(nodes, ref, "", 1, self, paths);
            print("Self", self);
            print("Root paths", paths);
            Map<String, Double> methods = new HashMap<>();
            for (var node : nodes) {
                String klass = node.getClassName();
                if (filters.stream().anyMatch(klass::contains))
                    methods.merge(klass + "#" + node.getMethodName(), weight(node), Double::sum);
            }
            if (!filters.isEmpty()) print("Inclusive", methods);
        }
    }

    private static void print(String title, Map<String, Double> times) {
        System.out.println(title);
        times.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(LIMIT)
                .forEach(entry -> System.out.printf("%.2f %s%n", entry.getValue(), entry.getKey()));
    }

    private static void walk(List<StackTraceNode> nodes, int index, String path, int depth,
                             Map<String, Double> self, Map<String, Double> paths) {
        var node = nodes.get(index);
        var method = node.getClassName() + "#" + node.getMethodName();
        var children = node.getChildrenRefsList();
        var childTime = children.stream().map(nodes::get).mapToDouble(SparkProfileSummary::weight).sum();
        self.merge(method, Math.max(0, weight(node) - childTime), Double::sum);
        var next = depth > PATH_DEPTH ? path : path.isEmpty() ? method : path + " > " + method;
        if (depth == PATH_DEPTH || depth < PATH_DEPTH && children.isEmpty()) paths.merge(next, weight(node), Double::sum);
        for (var child : children) walk(nodes, child, next, depth + 1, self, paths);
    }

    private static double weight(StackTraceNode node) {
        return node.getTimesList().stream().mapToDouble(Double::doubleValue).sum();
    }
}
