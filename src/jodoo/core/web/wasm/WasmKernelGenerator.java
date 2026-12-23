package jodoo.core.web.wasm;

/**
 * Build-time generator for the static WebAssembly MVP semantic domain kernel.
 *
 * <p>The generated binary exports {@code memory}, {@code eval_leaf},
 * {@code combine} and {@code prefix_eval}. {@code prefix_eval} evaluates Odoo
 * flat prefix domains over integer-encoded record fields entirely in linear
 * memory, with a bounded explicit frame stack and deterministic error codes.
 * The exact same bytes are checked into {@code addons/web/static/wasm/domain.wasm}
 * by the build utility so the browser never compiles or generates code at
 * runtime.</p>
 */
public final class WasmKernelGenerator {
    public static final String FILE = "domain.wasm";
    public static final int FRAME_BASE = 0x8000;
    public static final int FRAME_SIZE = 20;
    public static final int MAX_FRAMES = 32;
    public static final int DOMAIN_BASE = 0x1000;
    public static final int RECORD_BASE = 0x4000;

    private WasmKernelGenerator() {}

    public static byte[] build() {
        WasmAssembler a = new WasmAssembler();
        int ternary = a.type(3, true);
        int quaternary = a.type(4, true);
        int leaf = a.function(ternary);
        int combine = a.function(ternary);
        int prefix = a.function(quaternary);
        a.memory(1);
        a.exportFunc("eval_leaf", leaf);
        a.exportFunc("combine", combine);
        a.exportFunc("prefix_eval", prefix);
        a.exportMemory("memory");

        emitLeaf(a);
        emitCombine(a);
        emitPrefixEval(a);
        return a.build();
    }

    /** eval_leaf(op, lhs, rhs): op 4..9 maps to =, !=, <, <=, >, >=; otherwise -1. */
    private static void emitLeaf(WasmAssembler a) {
        a.body();
        comparison(a, 4, 0x46); // i32.eq
        comparison(a, 5, 0x47); // i32.ne
        comparison(a, 6, 0x48); // i32.lt_s
        comparison(a, 7, 0x4c); // i32.le_s
        comparison(a, 8, 0x4a); // i32.gt_s
        comparison(a, 9, 0x4e); // i32.ge_s
        a.i32Const(-1).ret();
        a.end();
        a.commitBody();
    }

    private static void comparison(WasmAssembler a, int op, int opcode) {
        a.localGet(0).i32Const(op).op(0x46) // local 0 == op
         .ifBlock()
         .localGet(1).localGet(2).op(opcode).ret()
         .end();
    }

    /** combine(op, a, b): 0 root identity, 1 and, 2 or, 3 not; otherwise -1. */
    private static void emitCombine(WasmAssembler a) {
        a.body();
        a.localGet(0).i32Const(1).op(0x46).ifBlock()
         .localGet(1).localGet(2).op(0x71).ret().end(); // i32.and
        a.localGet(0).i32Const(2).op(0x46).ifBlock()
         .localGet(1).localGet(2).op(0x72).ret().end(); // i32.or
        a.localGet(0).i32Const(3).op(0x46).ifBlock()
         .i32Const(1).localGet(1).op(0x6b).ret().end(); // 1 - a
        a.localGet(0).eqz().ifBlock()
         .localGet(1).ret().end();
        a.i32Const(-1).ret();
        a.end();
        a.commitBody();
    }

    /**
     * prefix_eval(domPtr, domLen, recPtr, recLen) -> i32.
     *
     * <p>Domain buffer: domLen entries of 12 bytes (op, field_id, value).
     * Record buffer: count followed by count pairs (field_id, value).
     * Control tokens 1 (&), 2 (|), 3 (!) push a frame on the bounded stack;
     * leaves 4..9 evaluate against the record and are fed up to the root.
     * Returns 1 (true), 0 (false) or -1 (malformed input / stack overflow).</p>
     */
    private static void emitPrefixEval(WasmAssembler a) {
        // Locals: 4 i, 5 fp, 6 v, 7 op, 8 fbase, 9 have, 10 need,
        //         11 acc, 12 frameOp, 13 j, 14 fieldId, 15 recBase,
        //         16 entry, 17 found, 18 value, 19 count, 20 done.
        a.body(17, 0x7f); // locals 4..20
        initRootFrame(a);

        a.label("exit").loop("dom_loop");
        a.localGet(4).localGet(1).op(0x4e) // i >= domLen
         .brIf("exit");
        a.localGet(0).localGet(4).i32Const(12).op(0x6c).op(0x6a).localSet(16);
        a.localGet(16).load(0).localSet(7);

        a.label("leaf");
        a.localGet(7).i32Const(3).op(0x4a) // op > 3
         .brIf("leaf");
        pushControlFrame(a);
        a.localGet(4).i32Const(1).op(0x6a).localSet(4);
        a.br("dom_loop");
        a.end(); // leaf block

        emitLeafLookup(a);
        feedValue(a);
        a.localGet(20).ifBlock().br("exit").end();
        a.localGet(4).i32Const(1).op(0x6a).localSet(4);
        a.br("dom_loop");
        a.end(); // dom_loop
        a.end(); // exit

        a.localGet(20).eqz().ifBlock().i32Const(-1).ret().end();
        a.localGet(5).ifBlock().i32Const(-1).ret().end();
        a.i32Const(FRAME_BASE).load(12).ret();
        a.end();
        a.commitBody();
    }

    private static void initRootFrame(WasmAssembler a) {
        a.i32Const(FRAME_BASE).i32Const(0).store(0)
         .i32Const(FRAME_BASE + 4).i32Const(1).store(0)
         .i32Const(FRAME_BASE + 8).i32Const(0).store(0)
         .i32Const(FRAME_BASE + 12).i32Const(1).store(0)
         .i32Const(0).localSet(4)  // i
         .i32Const(0).localSet(5)  // fp
         .i32Const(0).localSet(20); // done
    }

    private static void pushControlFrame(WasmAssembler a) {
        a.localGet(5).i32Const(MAX_FRAMES - 1).op(0x4e) // fp >= 31
         .ifBlock().i32Const(-1).ret().end();
        a.localGet(5).i32Const(1).op(0x6a).localSet(5);
        frameAddress(a);
        a.localSet(8);
        // frameOp = op
        a.localGet(8).localGet(7).store(0);
        // need = op == 3 ? 1 : 2
        a.localGet(8).i32Const(1).i32Const(2)
         .localGet(7).i32Const(3).op(0x46).select().store(4);
        // have = 0
        a.localGet(8).i32Const(0).store(8);
        // acc = op == 1 ? 1 : 0
        a.localGet(8).i32Const(1).i32Const(0)
         .localGet(7).i32Const(1).op(0x46).select().store(12);
    }

    private static void emitLeafLookup(WasmAssembler a) {
        a.localGet(2).load(0).localSet(19); // count
        a.localGet(2).i32Const(4).op(0x6a).localSet(15); // recBase
        a.localGet(16).load(4).localSet(14); // fieldId
        a.i32Const(0).localSet(13); // j
        a.i32Const(0).localSet(17); // found
        a.i32Const(0).localSet(18); // value

        a.label("scan_done").loop("scan_loop");
        a.localGet(13).localGet(19).op(0x4e).brIf("scan_done");
        a.localGet(15).localGet(13).i32Const(8).op(0x6c).op(0x6a).load(0)
         .localGet(14).op(0x46).ifBlock()
         .localGet(15).localGet(13).i32Const(8).op(0x6c).op(0x6a).load(4).localSet(18)
         .i32Const(1).localSet(17)
         .br("scan_done").end();
        a.localGet(13).i32Const(1).op(0x6a).localSet(13);
        a.br("scan_loop");
        a.end(); // scan_loop
        a.end(); // scan_done

        a.localGet(17).op(0x45).ifBlock().i32Const(-1).ret().end();
        a.localGet(7).localGet(18).localGet(16).load(8).call(0).localSet(6);
        a.localGet(6).i32Const(-1).op(0x46).ifBlock().i32Const(-1).ret().end();
    }

    private static void feedValue(WasmAssembler a) {
        a.label("feed_done").loop("feed_loop");
        a.localGet(5).i32Const(0).op(0x48) // fp < 0
         .ifBlock().i32Const(-1).ret().end();
        frameAddress(a);
        a.localSet(8);
        a.localGet(8).load(0).localSet(12); // frameOp
        // have = load(fbase + 8) + 1
        a.localGet(8).localGet(8).load(8).i32Const(1).op(0x6a).store(8);
        a.localGet(8).load(8).localSet(9);
        // v = combine(frameOp, v, acc)
        a.localGet(12).localGet(6).localGet(8).load(12).call(1).localSet(6);
        a.localGet(6).i32Const(-1).op(0x46).ifBlock().i32Const(-1).ret().end();
        a.localGet(8).localGet(6).store(12);
        a.localGet(8).load(4).localSet(10); // need
        a.localGet(9).localGet(10).op(0x48).brIf("feed_done"); // have < need
        // root frame completes
        a.localGet(12).op(0x45).ifBlock()
         .i32Const(1).localSet(20)
         .br("feed_done").end();
        // pop frame and feed parent
        a.localGet(5).i32Const(1).op(0x6b).localSet(5);
        a.br("feed_loop");
        a.end(); // feed_loop
        a.end(); // feed_done
    }

    private static void frameAddress(WasmAssembler a) {
        a.i32Const(FRAME_BASE).localGet(5).i32Const(FRAME_SIZE).op(0x6c).op(0x6a);
    }
}
