package ru.minelab.launcher.util;

import java.util.ArrayList;
import java.util.List;

public final class VersionComparator {
    private VersionComparator() {
    }

    public static int compare(String left, String right) {
        List<String> a = tokens(left);
        List<String> b = tokens(right);
        int max = Math.max(a.size(), b.size());
        for (int index = 0; index < max; index++) {
            String av = index < a.size() ? a.get(index) : "0";
            String bv = index < b.size() ? b.get(index) : "0";
            int result = compareToken(av, bv);
            if (result != 0) {
                return result;
            }
        }
        return 0;
    }

    private static int compareToken(String left, String right) {
        boolean leftNumber = left.chars().allMatch(Character::isDigit);
        boolean rightNumber = right.chars().allMatch(Character::isDigit);
        if (leftNumber && rightNumber) {
            return Long.compare(Long.parseLong(left), Long.parseLong(right));
        }
        if (leftNumber) {
            return 1;
        }
        if (rightNumber) {
            return -1;
        }
        return left.compareToIgnoreCase(right);
    }

    private static List<String> tokens(String version) {
        List<String> result = new ArrayList<>();
        StringBuilder token = new StringBuilder();
        Boolean numeric = null;
        for (char c : version.toCharArray()) {
            if (!Character.isLetterOrDigit(c)) {
                flush(result, token);
                numeric = null;
                continue;
            }
            boolean isNumeric = Character.isDigit(c);
            if (numeric != null && numeric != isNumeric) {
                flush(result, token);
            }
            token.append(c);
            numeric = isNumeric;
        }
        flush(result, token);
        return result;
    }

    private static void flush(List<String> result, StringBuilder token) {
        if (!token.isEmpty()) {
            result.add(token.toString());
            token.setLength(0);
        }
    }
}
