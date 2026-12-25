package jodoo.core.ir;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Content-addressed filestore for {@code ir.attachment} over the generic {@code Store}.
 *
 * <p>Files are laid out as {@code <root>/<sha1[0..2]>/<sha1[2..4]>/<sha1>}, matching
 * Odoo's SHA-1 sharding. All paths are derived from a validated 40-character lowercase
 * hex digest, so hostile {@code store_fname} or {@code checksum} values cannot traverse
 * outside the root. Writes are atomic via a temporary file plus move, and identical
 * content reuses the same file (content-based deduplication).</p>
 */
public final class AttachmentFilestore {
    private static final Pattern CHECKSUM = Pattern.compile("^[a-f0-9]{40}$");

    private final Path root;

    public AttachmentFilestore(Path root) {
        if (root == null) throw new IllegalArgumentException("filestore root is required");
        this.root = root.toAbsolutePath().normalize();
    }

    public Path root() { return root; }

    /** Returns a per-database shard using a validated database identifier. */
    public AttachmentFilestore forDatabase(String name) {
        if (name == null || !name.matches("^[a-z][a-z0-9_]{0,62}$"))
            throw new IllegalArgumentException("invalid filestore database name: " + name);
        return new AttachmentFilestore(root.resolve(name));
    }

    /** Validates a SHA-1 hex digest and returns the sharded file path. */
    public Path path(String checksum) {
        if (checksum == null || !CHECKSUM.matcher(checksum).matches())
            throw new IllegalArgumentException("invalid attachment checksum: " + checksum);
        return root.resolve(checksum.substring(0, 2))
                .resolve(checksum.substring(2, 4))
                .resolve(checksum);
    }

    /** Stores bytes under their SHA-1 digest, reusing an existing file if present. */
    public String put(byte[] bytes) throws IOException {
        if (bytes == null) throw new IllegalArgumentException("bytes are required");
        String checksum;
        try {
            checksum = AttachmentService.checksum(bytes);
        } catch (Exception e) {
            throw new IOException("SHA-1 unavailable", e);
        }
        Path target = path(checksum);
        if (Files.isRegularFile(target)) return checksum;
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), ".jodoo-", ".tmp");
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        return checksum;
    }

    /** Reads a stored file by checksum; returns null when the file does not exist. */
    public byte[] get(String checksum) throws IOException {
        Path target = path(checksum);
        return Files.isRegularFile(target) ? Files.readAllBytes(target) : null;
    }

    /** Lists every valid checksum currently stored on disk. */
    public Set<String> checksums() throws IOException {
        Set<String> out = new HashSet<>();
        if (!Files.isDirectory(root)) return out;
        try (var buckets = Files.list(root)) {
            for (Path bucket : buckets.toList()) {
                if (!Files.isDirectory(bucket)
                        || !bucket.getFileName().toString().matches("[a-f0-9]{2}")) continue;
                try (var prefixes = Files.list(bucket)) {
                    for (Path prefix : prefixes.toList()) {
                        if (!Files.isDirectory(prefix)
                                || !prefix.getFileName().toString().matches("[a-f0-9]{2}")) continue;
                        try (var files = Files.list(prefix)) {
                            for (Path file : files.toList()) {
                                String name = file.getFileName().toString();
                                if (CHECKSUM.matcher(name).matches() && Files.isRegularFile(file))
                                    out.add(name);
                            }
                        }
                    }
                }
            }
        }
        return out;
    }

    /** Removes stored files whose checksum is not in {@code referenced}; returns removal count. */
    public int gc(Collection<String> referenced) throws IOException {
        Set<String> keep = new HashSet<>();
        if (referenced != null)
            for (String c : referenced) if (c != null && CHECKSUM.matcher(c).matches()) keep.add(c);
        if (!Files.isDirectory(root)) return 0;
        int removed = 0;
        try (var buckets = Files.list(root)) {
            for (Path bucket : buckets.toList()) {
                if (!Files.isDirectory(bucket) || !bucket.getFileName().toString().matches("[a-f0-9]{2}"))
                    continue;
                try (var prefixes = Files.list(bucket)) {
                    for (Path prefix : prefixes.toList()) {
                        if (!Files.isDirectory(prefix)
                                || !prefix.getFileName().toString().matches("[a-f0-9]{2}")) continue;
                        try (var files = Files.list(prefix)) {
                            for (Path file : files.toList()) {
                                String name = file.getFileName().toString();
                                if (!CHECKSUM.matcher(name).matches() || keep.contains(name)) continue;
                                if (Files.deleteIfExists(file)) removed++;
                            }
                        }
                    }
                }
            }
        }
        return removed;
    }
}
