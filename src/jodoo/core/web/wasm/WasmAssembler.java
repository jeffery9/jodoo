package jodoo.core.web.wasm;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal WebAssembly MVP assembler using only the JDK.
 *
 * <p>Emits type, function, memory, export and code sections with symbolic
 * control-flow labels, so the static kernel binary is produced deterministically
 * at build time from readable Java source. No runtime compilation or class
 * generation is involved.</p>
 */
public final class WasmAssembler {
    private static final int I32 = 0x7f;
    private static final int BLOCK_EMPTY = 0x40;

    private final ByteArrayOutputStream type = new ByteArrayOutputStream();
    private final ByteArrayOutputStream func = new ByteArrayOutputStream();
    private final ByteArrayOutputStream memory = new ByteArrayOutputStream();
    private final ByteArrayOutputStream export = new ByteArrayOutputStream();
    private final ByteArrayOutputStream code = new ByteArrayOutputStream();
    private final List<byte[]> bodies = new ArrayList<>();
    private final List<String> exports = new ArrayList<>();
    private final List<Frame> frames = new ArrayList<>();
    private final List<Jump> jumps = new ArrayList<>();

    private int typeCount, funcCount, memoryCount, exportCount;

    private record Frame(String label) {}
    private record Jump(int patchPos, int depth) {}

    public WasmAssembler memory(int pages) {
        memoryCount++;
        uleb(memory, 1);
        memory.write(0x00); // limits: no maximum
        uleb(memory, pages);
        return this;
    }

    /** Declares a function type with i32 params and an optional i32 result. */
    public int type(int params, boolean result) {
        uleb(type, 0x60);
        uleb(type, params);
        for (int i = 0; i < params; i++) type.write(I32);
        uleb(type, result ? 1 : 0);
        if (result) type.write(I32);
        return typeCount++;
    }

    public int function(int typeIndex) {
        funcCount++;
        uleb(func, typeIndex);
        return funcCount - 1;
    }

    public void exportFunc(String name, int index) {
        exportCount++;
        str(export, name);
        export.write(0x00);
        uleb(export, index);
        exports.add(name);
    }

    public void exportMemory(String name) {
        exportCount++;
        str(export, name);
        export.write(0x02);
        uleb(export, 0);
        exports.add(name);
    }

    /** Starts a new function body; call end() to finish it. */
    public WasmAssembler body() {
        return body(0, 0);
    }

    /** Starts a function body with {@code count} extra locals of the given value type. */
    public WasmAssembler body(int count, int valType) {
        if (!frames.isEmpty() || !jumps.isEmpty())
            throw new IllegalStateException("unclosed control frame in previous function");
        code.reset();
        if (count <= 0) uleb(code, 0);
        else {
            uleb(code, 1); // one local declaration group
            uleb(code, count);
            code.write(valType);
        }
        return this;
    }

    public WasmAssembler label(String name) {
        frames.add(new Frame(name));
        code.write(0x02); // block
        code.write(BLOCK_EMPTY);
        return this;
    }

    public WasmAssembler loop(String name) {
        frames.add(new Frame(name));
        code.write(0x03); // loop
        code.write(BLOCK_EMPTY);
        return this;
    }

    public WasmAssembler end() {
        code.write(0x0b);
        if (!frames.isEmpty()) frames.remove(frames.size() - 1);
        return this;
    }

    public WasmAssembler br(String label) { return jump(0x0c, label); }

    public WasmAssembler brIf(String label) { return jump(0x0d, label); }

    private WasmAssembler jump(int opcode, String label) {
        int depth = -1;
        for (int i = frames.size() - 1; i >= 0; i--)
            if (frames.get(i).label().equals(label)) { depth = frames.size() - 1 - i; break; }
        if (depth < 0 || depth >= 128)
            throw new IllegalStateException("invalid WASM jump label: " + label);
        code.write(opcode);
        jumps.add(new Jump(code.size(), depth));
        code.write(depth);
        return this;
    }

    public WasmAssembler ifBlock() {
        frames.add(new Frame(""));
        code.write(0x04); // if
        code.write(BLOCK_EMPTY);
        return this;
    }

    public WasmAssembler elseBlock() {
        code.write(0x05);
        return this;
    }

    public WasmAssembler op(int opcode) { code.write(opcode); return this; }

    public WasmAssembler i32Const(int value) {
        code.write(0x41);
        sleb(code, value);
        return this;
    }

    public WasmAssembler localGet(int index) {
        code.write(0x20);
        uleb(code, index);
        return this;
    }

    public WasmAssembler localSet(int index) {
        code.write(0x21);
        uleb(code, index);
        return this;
    }

    public WasmAssembler load(int offset) {
        code.write(0x28);
        code.write(0x02); // natural alignment for i32
        uleb(code, offset);
        return this;
    }

    public WasmAssembler store(int offset) {
        code.write(0x36);
        code.write(0x02);
        uleb(code, offset);
        return this;
    }

    public WasmAssembler call(int index) {
        code.write(0x10);
        uleb(code, index);
        return this;
    }

    public WasmAssembler select() { code.write(0x1b); return this; }
    public WasmAssembler eqz() { code.write(0x45); return this; }
    public WasmAssembler drop() { code.write(0x1a); return this; }
    public WasmAssembler ret() { code.write(0x0f); return this; }

    public void commitBody() {
        if (!frames.isEmpty())
            throw new IllegalStateException("unclosed control flow in function body");
        byte[] instr = code.toByteArray();
        for (Jump jump : jumps) instr[jump.patchPos()] = (byte) jump.depth();
        jumps.clear();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        uleb(body, instr.length);
        body.writeBytes(instr);
        bodies.add(body.toByteArray());
    }

    public byte[] build() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] { 0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00 });
        ByteArrayOutputStream types = new ByteArrayOutputStream();
        uleb(types, typeCount);
        types.writeBytes(type.toByteArray());
        section(out, 1, types);
        ByteArrayOutputStream functions = new ByteArrayOutputStream();
        uleb(functions, funcCount);
        functions.writeBytes(func.toByteArray());
        section(out, 3, functions);
        section(out, 5, memory);
        ByteArrayOutputStream exports = new ByteArrayOutputStream();
        uleb(exports, exportCount);
        exports.writeBytes(export.toByteArray());
        section(out, 7, exports);
        ByteArrayOutputStream codeSection = new ByteArrayOutputStream();
        uleb(codeSection, bodies.size());
        for (byte[] body : bodies) codeSection.writeBytes(body);
        section(out, 10, codeSection);
        return out.toByteArray();
    }

    private static void section(ByteArrayOutputStream out, int id, ByteArrayOutputStream payload) {
        byte[] bytes = payload.toByteArray();
        out.write(id);
        uleb(out, bytes.length);
        out.writeBytes(bytes);
    }

    private static void str(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        uleb(out, bytes.length);
        out.writeBytes(bytes);
    }

    static void uleb(ByteArrayOutputStream out, int value) {
        int v = value;
        do {
            int b = v & 0x7f;
            v >>>= 7;
            if (v != 0) b |= 0x80;
            out.write(b);
        } while (v != 0);
    }

    static void sleb(ByteArrayOutputStream out, int value) {
        int v = value;
        boolean more;
        do {
            int b = v & 0x7f;
            v >>= 7;
            more = !((v == 0 && (b & 0x40) == 0) || (v == -1 && (b & 0x40) != 0));
            if (more) b |= 0x80;
            out.write(b);
        } while (more);
    }
}
