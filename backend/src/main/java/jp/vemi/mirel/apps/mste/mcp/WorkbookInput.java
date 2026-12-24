package jp.vemi.mirel.apps.mste.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import jp.vemi.mirel.foundation.mcp.McpGateway.Rejected;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import static jp.vemi.mirel.apps.mste.mcp.StructuredContract.problem;

/** Read each approved block once. Only mapped cells and their physical rows survive import. */
record WorkbookInput(List<Block> blocks, int cells) {
    static final int LIMIT = 8 * 1024 * 1024;
    record Line(int number, Map<String,Object> data) {}
    record Block(JsonNode spec, List<Line> rows) {}

    // Check published projections before exposing them to callers. A typo in a filter must fail closed.
    static void check(JsonNode mapping, JsonNode schema) {
        var keys = new HashSet<String>();
        var seen = new HashSet<String>();
        var columns = new HashSet<String>();
        if (!mapping.path("selector").isArray() || !mapping.path("outputs").isArray()
                || mapping.get("outputs").isEmpty() || mapping.get("outputs").size() > 32)
            throw Rejected.unavailable();
        for (var key : mapping.get("selector"))
            if (!key.asText().matches("[A-Za-z][A-Za-z0-9_]{0,63}") || !keys.add(key.asText()))
                throw Rejected.unavailable();
        for (var spec : mapping.get("outputs")) {
            var path = spec.path("path").asText();
            if (!path.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)?") || !seen.add(path))
                throw Rejected.unavailable();
            var target = schema;
            for (var part : path.split("[.]")) target = target.path("properties").path(part);
            if (spec.has("from")) {
                if (spec.size() != 2 || !keys.contains(spec.path("from").asText()) || !target.isObject())
                    throw Rejected.unavailable();
                continue;
            }
            spec.fieldNames().forEachRemaining(name -> {
                if (!Set.of("path","sheet","start","end","where","present","required","columns").contains(name))
                    throw Rejected.unavailable();
            });
            if (!"array".equals(target.path("type").asText()) || spec.path("sheet").asText().isBlank()
                    || !spec.path("columns").isObject() || spec.get("columns").isEmpty()
                    || spec.has("where") && !spec.get("where").isObject()
                    || spec.has("required") && !spec.get("required").isBoolean()
                    || spec.has("start") && !spec.get("start").isInt()
                    || spec.has("end") && !spec.get("end").isInt()) throw Rejected.unavailable();
            for (var ref : spec.path("where"))
                if (!keys.contains(ref.asText()) && !columns.contains(ref.asText())) throw Rejected.unavailable();
            var properties = target.path("items").path("properties");
            spec.get("columns").fieldNames().forEachRemaining(name -> {
                if (!properties.has(name)) throw Rejected.unavailable();
                columns.add("$" + path + "." + name);
            });
        }
    }

    static void checkSelector(JsonNode spec, Map<?,?> selector) {
        var keys = spec.path("selector");
        if (selector == null || !keys.isArray() || keys.size() != selector.size()) throw problem("selector");
        for (var key : keys)
            if (!(selector.get(key.asText()) instanceof String s) || s.isBlank() || s.length() > 128)
                throw problem("selector");
    }

    static WorkbookInput read(byte[] bytes, JsonNode mapping) {
        if (bytes.length > LIMIT || !mapping.path("outputs").isArray() || mapping.path("outputs").size() > 32)
            throw problem("limit");
        try {
            preflight(bytes);
            try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
                if (book.isMacroEnabled() || !book.getExternalLinksTable().isEmpty() || book.getNumberOfSheets() > 32)
                    throw problem("workbook");
                for (var part : book.getPackage().getParts()) {
                    if (part.isRelationshipPart()) continue;
                    for (var link : part.getRelationships())
                        if (link.getTargetMode() == org.apache.poi.openxml4j.opc.TargetMode.EXTERNAL)
                            throw problem("external_link");
                }
                int count = 0;
                for (Sheet sheet : book) {
                    if (sheet.getLastRowNum() >= 50000) throw problem("limit");
                    for (Row row : sheet) {
                        if (row.getLastCellNum() > 128) throw problem("limit");
                        for (Cell c : row) {
                            if (++count > 500000) throw problem("limit");
                            if (c.getCellType() == CellType.FORMULA || c.getCellType() == CellType.ERROR)
                                throw problem("cell_type");
                        }
                    }
                }
                var result = new ArrayList<Block>();
                int used = 0;
                for (var spec : mapping.get("outputs")) {
                    var rows = new ArrayList<Line>();
                    result.add(new Block(spec, rows));
                    if (spec.has("from")) continue;
                    Sheet sheet = book.getSheet(spec.path("sheet").asText());
                    if (sheet == null) throw problem("sheet");
                    var columns = new LinkedHashSet<String>();
                    spec.path("where").fieldNames().forEachRemaining(columns::add);
                    if (spec.has("present")) columns.add(spec.get("present").asText());
                    spec.path("columns").forEach(v -> {
                        if (v.isArray()) v.forEach(col -> columns.add(col.asText()));
                        else columns.add(v.asText());
                    });
                    if (columns.isEmpty() || columns.stream().anyMatch(c -> !c.matches("[A-Z]{1,2}")
                            || CellReference.convertColStringToIndex(c) >= 128)) throw problem("mapping");
                    int start = spec.path("start").asInt(2), end = spec.path("end").asInt(50000);
                    if (start < 1 || end < start || end > 50000) throw problem("mapping");
                    for (Row row : sheet) {
                        int number = row.getRowNum() + 1;
                        if (number < start || number > end) continue;
                        var values = new LinkedHashMap<String,Object>();
                        for (String col : columns) {
                            var cell = row.getCell(CellReference.convertColStringToIndex(col));
                            if (cell == null || cell.getCellType() == CellType.BLANK) continue;
                            if (++used > 500000) throw problem("limit");
                            values.put(col, value(cell));
                        }
                        if (!values.isEmpty()) rows.add(new Line(number, values));
                    }
                }
                return new WorkbookInput(result, used);
            }
        } catch (Rejected error) {
            throw error;
        } catch (Exception invalid) {
            throw problem("workbook");
        }
    }

    private static Object value(Cell cell) {
        return switch (cell.getCellType()) {
            case BOOLEAN -> cell.getBooleanCellValue();
            case STRING -> cell.getStringCellValue();
            case NUMERIC -> {
                double n = cell.getNumericCellValue();
                if (DateUtil.isCellDateFormatted(cell) || !Double.isFinite(n) || Math.abs(n) > 999999999999999L)
                    throw problem("cell_type");
                if (n == Math.rint(n)) yield (long)n;
                yield n;
            }
            default -> throw problem("cell_type");
        };
    }

    private static void preflight(byte[] data) throws IOException {
        var names = new HashSet<String>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            int remaining = 64 * 1024 * 1024;
            var buffer = new byte[8192];
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                String name = entry.getName().toLowerCase(Locale.ROOT);
                if (!names.add(name) || names.size() > 256 || name.endsWith(".bin") || name.contains("externallinks/"))
                    throw problem("workbook");
                for (int n; (n = zip.read(buffer)) != -1;)
                    if ((remaining -= n) < 0) throw problem("limit");
            }
        }
        if (!names.contains("xl/workbook.xml")) throw problem("workbook");
    }

    void bind(Map<?,?> selector, Map<String,Object> inputs, Map<String,String> cells) {
        var projected = new LinkedHashMap<String,Object>();
        for (var block : blocks) {
            JsonNode spec = block.spec();
            String key = spec.path("path").asText();
            if (!key.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)?")) throw problem("mapping");
            if (spec.has("from")) {
                if (projected.put(key, Objects.requireNonNull(selector.get(spec.get("from").asText()))) != null)
                    throw problem("mapping");
                continue;
            }
            var filters = new HashMap<String,Set<Object>>();
            spec.path("where").fields().forEachRemaining(filter -> {
                String ref = filter.getValue().asText();
                Set<Object> keys = new HashSet<>();
                if (ref.startsWith("$")) {
                    // Only earlier output tables may be referenced, e.g. $fields.group.
                    int split = ref.lastIndexOf('.');
                    var parent = projected.get(ref.substring(1, split));
                    if (!(parent instanceof List<?> list)) throw problem("mapping");
                    for (var r : list) keys.add(Objects.requireNonNull(((Map<?,?>)r).get(ref.substring(split+1))));
                } else keys.add(Objects.requireNonNull(selector.get(ref)));
                filters.put(filter.getKey(), keys);
            });
            var rows = new ArrayList<Map<String,Object>>();
            String prefix = "/" + key.replace('.', '/') + "/";
            for (Line row : block.rows()) {
                if (filters.entrySet().stream().anyMatch(f -> !f.getValue().contains(row.data().get(f.getKey()))))
                    continue;
                if (spec.has("present") && !row.data().containsKey(spec.get("present").asText())) continue;
                if (rows.size() >= 2000) throw problem("limit");
                var record = new LinkedHashMap<String,Object>();
                spec.path("columns").fields().forEachRemaining(column -> {
                    String field = column.getKey();
                    String path = prefix + rows.size() + "/" + field;
                    JsonNode ref = column.getValue();
                    String sheet = spec.get("sheet").asText() + "!";
                    if (ref.isArray()) {
                        var items = new ArrayList<Object>();
                        for (var col : ref) {
                            cells.put(path + "/" + items.size(), sheet + col.asText() + row.number());
                            items.add(row.data().get(col.asText()));
                        }
                        record.put(field, items);
                    } else {
                        cells.put(path, sheet + ref.asText() + row.number());
                        if (row.data().containsKey(ref.asText())) record.put(field, row.data().get(ref.asText()));
                    }
                });
                rows.add(record);
            }
            if (rows.isEmpty() && spec.path("required").asBoolean(true)) throw Rejected.unavailable();
            if (projected.put(key, rows) != null) throw problem("mapping");
        }
        Map<String,Map<String,Object>> objects = new HashMap<>();
        projected.forEach((key, value) -> {
            int dot = key.indexOf('.');
            if (dot < 0) {
                if (inputs.containsKey(key)) throw problem("source_conflict");
                inputs.put(key, value);
            } else objects.computeIfAbsent(key.substring(0,dot), k -> new LinkedHashMap<>()).put(key.substring(dot+1), value);
        });
        objects.forEach((k,v) -> {
            if (inputs.containsKey(k)) throw problem("source_conflict");
            inputs.put(k,v);
        });
    }
}
