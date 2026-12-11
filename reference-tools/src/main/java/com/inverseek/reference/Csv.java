package com.inverseek.reference;

import java.util.*;
import static com.inverseek.reference.Artifacts.require;

/** RFC-4180 fields, including commas, quotes and embedded newlines. */
final class Csv {
    private Csv() {}
    static List<List<String>> parse(String text) {
        require(!text.startsWith("\ufeff"), "CSV BOM is not allowed");
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false, closed = false, started = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') { field.append('"'); i++; }
                    else { quoted = false; closed = true; }
                } else field.append(c);
            } else if (c == ',' || c == '\n' || c == '\r') {
                row.add(field.toString()); field.setLength(0); closed = false; started = false;
                if (c != ',') {
                    if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                    rows.add(List.copyOf(row)); row.clear();
                }
            } else {
                require(!closed, "Character after closing CSV quote");
                if (c == '"') { require(!started, "Quote inside unquoted CSV field"); quoted = true; }
                else field.append(c);
                started = true;
            }
        }
        require(!quoted, "Unclosed CSV quote");
        if (started || closed || !row.isEmpty() || field.length() > 0) {
            row.add(field.toString()); rows.add(List.copyOf(row));
        }
        return rows;
    }

    static String encode(List<List<String>> rows) {
        StringBuilder result = new StringBuilder();
        for (List<String> row : rows) {
            for (int i = 0; i < row.size(); i++) {
                if (i > 0) result.append(',');
                String value = row.get(i);
                if (value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
                    result.append('"').append(value.replace("\"", "\"\"")).append('"');
                else result.append(value);
            }
            result.append('\n');
        }
        return result.toString();
    }
}
