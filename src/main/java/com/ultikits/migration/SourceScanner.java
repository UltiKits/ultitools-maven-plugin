package com.ultikits.migration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** Matches type names using package and import declarations without resolving Java symbols. */
public final class SourceScanner {
    private final Map<String, List<MigrationTable.Entry>> qualified = new HashMap<>();
    private final Map<String, List<MigrationTable.Entry>> simple = new HashMap<>();
    private final int longestName;

    public SourceScanner(List<MigrationTable.Entry> entries) {
        int longest = 0;
        for (MigrationTable.Entry entry : entries) {
            qualified.computeIfAbsent(entry.qualifiedName, key -> new ArrayList<>()).add(entry);
            longest = Math.max(longest, entry.qualifiedName.length());
            simple.computeIfAbsent(entry.simpleName, key -> new ArrayList<>()).add(entry);
        }
        longestName = longest;
    }

    /** Reports each matching entry at most once per line, using one-based source lines. */
    public void scan(String source, BiConsumer<Integer, MigrationTable.Entry> report) {
        if (qualified.isEmpty()) {
            return;
        }
        NameContext names = NameContext.read(source);
        Map<MigrationTable.Entry, Integer> lastReport = new HashMap<>();
        Lexer lexer = new Lexer(source);
        String previous = "";
        String declaration = "";
        Token token = lexer.next();
        while (token != null) {
            if ("package".equals(token.text) || "import".equals(token.text)) {
                declaration = token.text;
            } else if (";".equals(token.text)) {
                declaration = "";
            }
            if (!token.identifier || token.text.equals(declaration)) {
                previous = token.text;
                token = lexer.next();
                continue;
            }
            Token first = token;
            token = lexer.next();
            boolean dotted = token != null && ".".equals(token.text);
            boolean annotation = "@".equals(previous);
            if (declaration.isEmpty() && !(annotation && dotted)) {
                List<MigrationTable.Entry> candidates = simple.get(first.text);
                if (candidates != null) {
                    for (MigrationTable.Entry entry : candidates) {
                        if (entry.annotation == annotation && names.binds(first.text, entry.qualifiedName)) {
                            report(entry, first.line, lastReport, report);
                        }
                    }
                }
            }
            if (dotted) {
                StringBuilder name = new StringBuilder(first.text);
                while (token != null && ".".equals(token.text)) {
                    token = lexer.next();
                    if (token == null || !token.identifier) {
                        break;
                    }
                    if (!"package".equals(declaration) && name.length() <= longestName) {
                        name.append('.').append(token.text);
                        // A matched type can prefix a nested type, static member or class literal.
                        report(qualified.get(name.toString()), first.line, lastReport, report);
                    }
                    token = lexer.next();
                }
            }
            previous = "";
        }
    }

    private static void report(List<MigrationTable.Entry> entries, int line,
                               Map<MigrationTable.Entry, Integer> lastReport,
                               BiConsumer<Integer, MigrationTable.Entry> report) {
        if (entries != null) {
            for (MigrationTable.Entry entry : entries) {
                report(entry, line, lastReport, report);
            }
        }
    }

    private static void report(MigrationTable.Entry entry, int line, Map<MigrationTable.Entry, Integer> lastReport,
                               BiConsumer<Integer, MigrationTable.Entry> report) {
        Integer previous = lastReport.put(entry, line);
        if (previous == null || previous != line) {
            report.accept(line, entry);
        }
    }

    private static final class NameContext {
        private String packageName = "";
        private final Map<String, String> singleImports = new HashMap<>();
        private final Set<String> wildcardImports = new HashSet<>();

        private static NameContext read(String source) {
            // A package annotation can precede the declarations that determine its binding.
            NameContext names = new NameContext();
            Lexer lexer = new Lexer(source);
            Token token;
            while ((token = lexer.next()) != null) {
                boolean packageDeclaration = "package".equals(token.text);
                if (!packageDeclaration && !"import".equals(token.text)) {
                    continue;
                }
                token = lexer.next();
                if (token == null || !token.identifier || "static".equals(token.text)) {
                    continue;
                }
                StringBuilder name = new StringBuilder(token.text);
                String last = token.text;
                while ((token = lexer.next()) != null && ".".equals(token.text)) {
                    token = lexer.next();
                    if (token == null || !token.identifier) {
                        break;
                    }
                    last = token.text;
                    name.append('.').append(last);
                }
                if (token != null && ";".equals(token.text)) {
                    if (packageDeclaration) {
                        names.packageName = name.toString();
                    } else {
                        names.singleImports.put(last, name.toString());
                    }
                } else if (!packageDeclaration && token != null && "*".equals(token.text)
                        && (token = lexer.next()) != null && ";".equals(token.text)) {
                    names.wildcardImports.add(name.toString());
                }
            }
            return names;
        }

        private boolean binds(String simpleName, String qualifiedName) {
            String imported = singleImports.get(simpleName);
            if (imported != null) {
                return imported.equals(qualifiedName);
            }
            int separator = qualifiedName.lastIndexOf('.');
            String owner = separator < 0 ? "" : qualifiedName.substring(0, separator);
            return owner.equals(packageName) || wildcardImports.contains(owner);
        }
    }

    private static final class Token {
        private final String text;
        private final int line;
        private final boolean identifier;

        private Token(String text, int line, boolean identifier) {
            this.text = text;
            this.line = line;
            this.identifier = identifier;
        }
    }

    private static final class Lexer {
        private final String source;
        private int offset;
        private int line = 1;

        private Lexer(String source) {
            this.source = source;
        }

        private Token next() {
            while (offset < source.length()) {
                char c = source.charAt(offset);
                if (Character.isWhitespace(c) || (offset == 0 && c == '\uFEFF')) {
                    advance();
                } else if (source.startsWith("//", offset)) {
                    while (offset < source.length() && !lineEnd(source.charAt(offset))) {
                        advance();
                    }
                } else if (source.startsWith("/*", offset)) {
                    offset += 2;
                    while (offset < source.length() && !source.startsWith("*/", offset)) {
                        advance();
                    }
                    if (offset < source.length()) {
                        offset += 2;
                    }
                } else {
                    int start = offset;
                    int startLine = line;
                    if (c == '"' || c == '\'') {
                        skipLiteral(c);
                        return new Token("", startLine, false);
                    }
                    int codePoint = source.codePointAt(offset);
                    if (Character.isJavaIdentifierStart(codePoint)) {
                        offset += Character.charCount(codePoint);
                        while (offset < source.length()
                                && Character.isJavaIdentifierPart(codePoint = source.codePointAt(offset))) {
                            offset += Character.charCount(codePoint);
                        }
                        return new Token(source.substring(start, offset), startLine, true);
                    }
                    advance();
                    return new Token(source.substring(start, offset), startLine, false);
                }
            }
            return null;
        }

        private void skipLiteral(char quote) {
            String delimiter = source.startsWith("\"\"\"", offset) ? "\"\"\"" : String.valueOf(quote);
            boolean multiline = delimiter.length() == 3;
            offset += delimiter.length();
            while (offset < source.length()) {
                if (source.startsWith(delimiter, offset)) {
                    offset += delimiter.length();
                    return;
                }
                char c = source.charAt(offset);
                if (!multiline && lineEnd(c)) {
                    return;
                }
                advance();
                if (c == '\\' && offset < source.length() && (multiline || !lineEnd(source.charAt(offset)))) {
                    advance();
                }
            }
        }

        private void advance() {
            char c = source.charAt(offset++);
            if (c == '\r' || (c == '\n' && (offset == 1 || source.charAt(offset - 2) != '\r'))) {
                line++;
            }
        }

        private static boolean lineEnd(char ch) {
            return ch == '\r' || ch == '\n';
        }
    }
}
