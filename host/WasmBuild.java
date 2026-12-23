package jodoo.host;

import jodoo.core.web.wasm.WasmKernelGenerator;

import java.nio.file.Files;
import java.nio.file.Path;

/** Build-time utility that emits the checked-in static WebAssembly kernel. */
public final class WasmBuild {
    private WasmBuild() {}

    public static void main(String[] args) throws Exception {
        Path target = Path.of("addons/web/static/wasm", WasmKernelGenerator.FILE);
        Files.createDirectories(target.getParent());
        byte[] wasm = WasmKernelGenerator.build();
        Files.write(target, wasm);
        System.out.println("Generated " + target + " (" + wasm.length + " bytes)");
    }
}
