package com.meteorite.unsuspiciousblock.platform.loot;

import net.neoforged.fml.ModList;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.List;
import java.util.regex.Pattern;

final class ModVersionRange {
    private static final Pattern VERSION = Pattern.compile(
            "(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)"
                    + "(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?");
    private static final Pattern NUMERIC = Pattern.compile("[0-9]+");
    private static final Pattern INTERVAL = Pattern.compile("([\\[(])\\s*([^,\\[\\]()]*?)\\s*(?:,\\s*([^,\\[\\]()]*?)\\s*)?([)\\]])");

    private ModVersionRange() {}

    static @Nullable String installed(String modId) {
        return ModList.get().getModContainerById(modId)
                .map(container -> container.getModInfo().getVersion().toString()).orElse(null);
    }

    /** 使用 Maven 区间的端点语法与 SemVer 的版本顺序，构建元数据不参与排序。 */
    static void require(String modId, @Nullable String range, @Nullable String exact) {
        String mismatch = mismatch(modId, range, exact);
        if (mismatch != null) {
            throw new IllegalArgumentException(mismatch);
        }
    }

    static @Nullable String mismatch(String modId, @Nullable String range, @Nullable String exact) {
        if (range == null && exact == null) return null;
        if (range != null && exact != null) throw new IllegalArgumentException("Use mod_version or mod_version_range");
        String actual = installed(modId);
        String expected = range == null ? exact : range;
        boolean matches = range == null ? exact.equals(actual) : contains(range, actual == null ? null : Version.parse(actual));
        return matches ? null : modId + " version " + actual + " does not match " + expected;
    }

    private static boolean contains(String raw, @Nullable Version version) {
        String range = raw.strip();
        if (!range.startsWith("[") && !range.startsWith("(")) {
            return Version.parse(range).equals(version);
        }
        var interval = INTERVAL.matcher(range);
        boolean matches = false;
        int start = 0;
        while (true) {
            interval.region(start, range.length());
            if (!interval.lookingAt()) throw new IllegalArgumentException("Invalid mod_version_range: " + range);
            String lower = interval.group(2);
            String upper = interval.group(3);
            boolean includesLower = interval.group(1).equals("[");
            boolean includesUpper = interval.group(4).equals("]");
            if (upper == null) {
                if (lower.isEmpty() || !includesLower || !includesUpper) {
                    throw new IllegalArgumentException("Invalid exact mod_version_range: " + range);
                }
                matches |= Version.parse(lower).equals(version);
            } else {
                Version low = lower.isEmpty() ? null : Version.parse(lower);
                Version high = upper.isEmpty() ? null : Version.parse(upper);
                if ((low == null && (high == null || includesLower)) || (high == null && includesUpper)
                        || (low != null && high != null && (low.compareTo(high) > 0
                        || low.compareTo(high) == 0 && !(includesLower && includesUpper)))) {
                    throw new IllegalArgumentException("Invalid mod_version_range bounds: " + range);
                }
                matches |= version != null && (low == null || version.compareTo(low) > 0 || includesLower && version.compareTo(low) == 0)
                        && (high == null || version.compareTo(high) < 0 || includesUpper && version.compareTo(high) == 0);
            }
            start = interval.end();
            if (start == range.length()) return matches;
            while (start < range.length() && Character.isWhitespace(range.charAt(start))) start++;
            if (start == range.length() || range.charAt(start++) != ',') {
                throw new IllegalArgumentException("Invalid mod_version_range separator: " + range);
            }
            while (start < range.length() && Character.isWhitespace(range.charAt(start))) start++;
        }
    }

    private record Version(BigInteger major, BigInteger minor, BigInteger patch,
                           List<String> prerelease) implements Comparable<Version> {
        static Version parse(String raw) {
            var match = VERSION.matcher(raw);
            if (!match.matches()) throw new IllegalArgumentException("Invalid SemVer version: " + raw);
            var labels = match.group(4) == null ? List.<String>of() : List.of(match.group(4).split("\\."));
            for (String label : labels) {
                if (label.length() > 1 && label.startsWith("0") && NUMERIC.matcher(label).matches()) {
                    throw new IllegalArgumentException("Invalid SemVer prerelease: " + raw);
                }
            }
            return new Version(new BigInteger(match.group(1)), new BigInteger(match.group(2)),
                    new BigInteger(match.group(3)), labels);
        }

        @Override
        public int compareTo(Version other) {
            int result = major.compareTo(other.major);
            if (result == 0) result = minor.compareTo(other.minor);
            if (result == 0) result = patch.compareTo(other.patch);
            if (result != 0) return result;
            if (prerelease.isEmpty() || other.prerelease.isEmpty()) {
                return Boolean.compare(prerelease.isEmpty(), other.prerelease.isEmpty());
            }
            for (int index = 0; index < Math.min(prerelease.size(), other.prerelease.size()); index++) {
                String left = prerelease.get(index);
                String right = other.prerelease.get(index);
                boolean leftNumeric = NUMERIC.matcher(left).matches();
                boolean rightNumeric = NUMERIC.matcher(right).matches();
                result = leftNumeric && rightNumeric ? new BigInteger(left).compareTo(new BigInteger(right))
                        : leftNumeric != rightNumeric ? Boolean.compare(rightNumeric, leftNumeric) : left.compareTo(right);
                if (result != 0) return result;
            }
            return Integer.compare(prerelease.size(), other.prerelease.size());
        }
    }
}
