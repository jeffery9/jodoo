package jodoo.core.web;

import jodoo.core.module.AddonPackage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Reads physical bundle files, minifies and merges them into one compiled file
 * per bundle/kind, and caches the result on the local filesystem so later
 * requests return the cached bytes directly. No external minifier is used.
 */
public final class AssetBundleCompiler {
    public static final String CACHE_PROPERTY = "jodoo.assets.cache";
    public static final String CACHE_DIR_DEFAULT = "out/assets-cache";
    private static final int MAX_CACHE_FILES = 128;

    private AssetBundleCompiler() {}

    /** Returns the merged, minified content for one bundle kind, from cache when possible. */
    public static String content(AssetPipeline.Bundle bundle, String kind) throws IOException {
        if (!List.of("css", "js", "xml").contains(kind))
            throw new IllegalArgumentException("unsupported compiled asset type: " + kind);
        Path dir = Path.of(System.getProperty(CACHE_PROPERTY, CACHE_DIR_DEFAULT));
        Path file = dir.resolve(bundle.name() + "." + bundle.version() + "." + kind);
        if (Files.isRegularFile(file)) return Files.readString(file, StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder();
        for (AssetPipeline.Asset asset : bundle.assets()) {
            if (!kind.equals(asset.kind())) continue;
            String source = AddonPackage.text(asset.addon(), asset.resource());
            if ("xml".equals(kind))
                out.append("<!-- ").append(asset.url()).append(" -->\n");
            else
                out.append("/* ").append(asset.url()).append(" */\n");
            out.append(minify(source, kind)).append('\n');
        }
        String compiled = out.toString();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, "asset-", ".tmp");
        try {
            Files.writeString(tmp, compiled, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        prune(dir);
        return compiled;
    }

    /** Conservative minification: comments and redundant whitespace only, never code rewriting. */
    public static String minify(String source, String kind) {
        return switch (kind) {
            case "css" -> css(source);
            case "js" -> js(source);
            default -> xml(source);
        };
    }

    private static String css(String source) {
        String noComments = source.replaceAll("/\\*[\\s\\S]*?\\*/", "");
        return noComments.replaceAll("[ \\t]*\\r?\\n[ \\t]*", "\n")
                .replaceAll("\\s*([{}:;,])\\s*", "$1")
                .replaceAll("\\n{2,}", "\n").trim();
    }

    private static String js(String source) {
        StringBuilder out = new StringBuilder();
        char quote = 0;
        boolean lineComment = false;
        boolean blockComment = false;
        boolean template = false;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : 0;
            if (lineComment) {
                if (c == '\n') { lineComment = false; out.append(c); }
                continue;
            }
            if (blockComment) {
                if (c == '*' && next == '/') { blockComment = false; i++; }
                continue;
            }
            if (quote != 0) {
                out.append(c);
                if (c == '\\' && next != 0) { out.append(next); i++; }
                else if (c == quote) quote = 0;
                continue;
            }
            if (template) {
                out.append(c);
                if (c == '\\' && next != 0) { out.append(next); i++; }
                else if (c == '`') template = false;
                continue;
            }
            if (c == '/' && next == '/') { lineComment = true; i++; continue; }
            if (c == '/' && next == '*') { blockComment = true; i++; continue; }
            if (c == '"' || c == '\'') { quote = c; out.append(c); continue; }
            if (c == '`') { template = true; out.append(c); continue; }
            out.append(c);
        }
        StringBuilder trimmed = new StringBuilder();
        for (String line : out.toString().split("\n", -1)) {
            String t = line.replaceAll("[ \\t]+$", "");
            if (t.isEmpty()) continue;
            trimmed.append(t).append('\n');
        }
        return trimmed.toString().trim();
    }

    private static String xml(String source) {
        return source.replaceAll(">\\s+<", "><").trim();
    }

    private static void prune(Path dir) throws IOException {
        List<Path> files = new ArrayList<>();
        try (var stream = Files.list(dir)) {
            stream.filter(p -> p.getFileName().toString().contains(".")).forEach(files::add);
        }
        if (files.size() <= MAX_CACHE_FILES) return;
        files.sort(Comparator.comparingLong((Path p) -> {
            try { return Files.getLastModifiedTime(p).toMillis(); }
            catch (IOException e) { return 0L; }
        }));
        for (int i = 0; i < files.size() - MAX_CACHE_FILES; i++) Files.deleteIfExists(files.get(i));
    }
}
