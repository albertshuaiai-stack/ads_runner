package com.admire.cars.runner.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * 后端算好的统计行在后端排序、分页, 只把当前页返回给前端; 返回结构与 Spring Page 一致 (content/number/size/totalElements/totalPages)
 * Sort and page computed stats rows on the server and return only the current page, shaped like a Spring Page
 */
final class StatsRowPager {

    static final int MAX_PAGE_SIZE = 200;

    private StatsRowPager() {
    }

    static Map<String, Object> page(List<Map<String, Object>> rows, String sortBy, String sortDir, int page, int size) {
        return page(rows, sortBy, sortDir, page, size, (row, key) -> row.get(key));
    }

    // sortBy 为空保持原顺序; 空值不论升降序都排最后; 数字(含数字串)按数值, 其余按不区分大小写的文本
    // Empty sortBy keeps the original order; empty values always go last; numbers (and numeric strings) compare numerically
    static Map<String, Object> page(List<Map<String, Object>> rows, String sortBy, String sortDir, int page, int size,
                                    BiFunction<Map<String, Object>, String, Object> valueOf) {
        List<Map<String, Object>> sorted = new ArrayList<>(rows);
        if (sortBy != null && !sortBy.isBlank()) {
            boolean ascending = "asc".equalsIgnoreCase(sortDir);
            Comparator<Object> values = ascending ? StatsRowPager::compareValues : (a, b) -> compareValues(b, a);
            sorted.sort((left, right) -> {
                Object a = valueOf.apply(left, sortBy);
                Object b = valueOf.apply(right, sortBy);
                boolean aEmpty = isEmpty(a);
                boolean bEmpty = isEmpty(b);
                if (aEmpty || bEmpty) {
                    return aEmpty == bEmpty ? 0 : aEmpty ? 1 : -1;
                }
                return values.compare(a, b);
            });
        }
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        int total = sorted.size();
        int totalPages = Math.max((total + safeSize - 1) / safeSize, 1);
        int safePage = Math.min(Math.max(page, 0), totalPages - 1);
        int from = Math.min(safePage * safeSize, total);
        int to = Math.min(from + safeSize, total);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", new ArrayList<>(sorted.subList(from, to)));
        result.put("number", safePage);
        result.put("size", safeSize);
        result.put("totalElements", total);
        result.put("totalPages", totalPages);
        return result;
    }

    private static boolean isEmpty(Object value) {
        return value == null || (value instanceof String text && text.isBlank());
    }

    static int compareValues(Object left, Object right) {
        BigDecimal a = asNumber(left);
        BigDecimal b = asNumber(right);
        if (a != null && b != null) {
            return a.compareTo(b);
        }
        return String.valueOf(left).compareToIgnoreCase(String.valueOf(right));
    }

    private static BigDecimal asNumber(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        if (value instanceof String text && text.matches("-?\\d+(\\.\\d+)?")) {
            return new BigDecimal(text);
        }
        return null;
    }
}
